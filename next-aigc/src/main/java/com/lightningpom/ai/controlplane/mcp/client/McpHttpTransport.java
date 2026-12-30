/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.ai.controlplane.mcp.client;

import java.io.Closeable;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.util.Timeout;

/**
 * Apache execution boundary: no system properties/proxy, no redirects, no automatic retries, and a
 * guarded DNS resolver. One transport can be shared by independently initialized server sessions.
 */
public final class McpHttpTransport implements Closeable {

    private final McpClientProperties properties;
    private final CloseableHttpClient http;
    private final ScheduledExecutorService cancellationScheduler;
    private final AtomicLong requestIds = new AtomicLong();

    public McpHttpTransport(McpClientProperties properties) {
        this(properties, McpHttpClientFactory.create(properties), timeoutScheduler());
    }

    private static ScheduledExecutorService timeoutScheduler() {
        return Executors.newScheduledThreadPool(
                2,
                runnable -> Thread.ofPlatform()
                        .daemon()
                        .name("lightningpom-mcp-timeouts")
                        .unstarted(runnable));
    }

    McpHttpTransport(
            McpClientProperties properties, CloseableHttpClient http, ScheduledExecutorService cancellationScheduler) {
        this.properties = Objects.requireNonNull(properties);
        this.http = Objects.requireNonNull(http);
        this.cancellationScheduler = cancellationScheduler;
    }

    public McpClientProperties properties() {
        return properties;
    }

    long nextRequestId() {
        return requestIds.incrementAndGet();
    }

    @SuppressWarnings("deprecation")
    Exchange open(
            long requestId,
            RemoteMcpCall owner,
            RemoteMcpEndpoint endpoint,
            Object jsonRpcRequest,
            String sessionId,
            String protocolVersion,
            Duration timeout,
            boolean notification) {
        byte[] payload = McpClientJson.writeBytes(jsonRpcRequest);
        rejectOversizedPayload(payload);
        HttpPost request = buildRequest(endpoint, sessionId, protocolVersion, timeout, payload);
        ActiveCall active = attachActiveCall(requestId, owner, request);
        ScheduledFuture<?> watchdog = scheduleCancellation(active::timeoutAndClose, timeout);
        try {
            /*
             * HttpClient 5.6 deprecated this no-handler overload in favour of the response-handler form, but
             * that form hands the response to the framework as soon as the handler returns: the transport
             * keeps the stream open for a later bounded/SSE read, which the handler lifecycle would close
             * first. Until the library offers a non-handling execute that still yields an owned response,
             * this call stays and the warning is suppressed deliberately.
             */
            active.response = http.execute(request);
            return new Exchange(active, notification, watchdog);
        } catch (IllegalStateException | IllegalArgumentException failure) {
            active.closeStreamsQuietly();
            throw classify(active, failure);
        } catch (IOException failure) {
            active.closeStreamsQuietly();
            throw classify(active, failure);
        }
    }

    private void rejectOversizedPayload(byte[] payload) {
        if (payload.length > properties.maxToolArgumentsBytes() * 4L + 16_384L) {
            throw new McpTransportException(McpTransportException.Category.REQUEST_REJECTED);
        }
    }

    private HttpPost buildRequest(
            RemoteMcpEndpoint endpoint, String sessionId, String protocolVersion, Duration timeout, byte[] payload) {
        HttpPost request = new HttpPost(endpoint.url());
        RequestConfig config = RequestConfig.custom()
                .setResponseTimeout(Timeout.of(timeout))
                .setConnectionRequestTimeout(Timeout.of(properties.connectTimeout()))
                .setRedirectsEnabled(false)
                .setCircularRedirectsAllowed(false)
                .setMaxRedirects(0)
                .setAuthenticationEnabled(false)
                .setContentCompressionEnabled(false)
                .setHardCancellationEnabled(true)
                .build();
        request.setConfig(config);
        request.setEntity(new ByteArrayEntity(payload, ContentType.APPLICATION_JSON));
        request.setHeader("Accept", "application/json, text/event-stream");
        request.setHeader(
                "MCP-Protocol-Version", protocolVersion == null ? RemoteMcpClient.PREFERRED_PROTOCOL : protocolVersion);
        request.setHeader("User-Agent", "lightningpom-mcp/" + RemoteMcpClient.CLIENT_VERSION);
        applySessionHeader(request, sessionId);
        for (var header : endpoint.headers().entrySet()) {
            request.setHeader(header.getKey(), header.getValue());
        }
        return request;
    }

    private static void applySessionHeader(HttpPost request, String sessionId) {
        if (sessionId != null && !sessionId.isBlank()) {
            request.setHeader("Mcp-Session-Id", sessionId);
        }
    }

    private static ActiveCall attachActiveCall(long requestId, RemoteMcpCall owner, HttpPost request) {
        ActiveCall active = new ActiveCall(requestId, request);
        if (owner != null && owner.cancelled()) {
            throw new McpTransportException(McpTransportException.Category.CANCELLED);
        }
        if (owner != null) {
            owner.attach(active);
        }
        return active;
    }

    private McpTransportException classify(ActiveCall active, Throwable failure) {
        if (active.cancelledByCaller) {
            return new McpTransportException(McpTransportException.Category.CANCELLED);
        }
        if (active.timedOut) {
            return new McpTransportException(McpTransportException.Category.TIMEOUT);
        }
        return classify(failure);
    }

    private McpTransportException classify(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof ResponseTooLargeException) {
                return new McpTransportException(McpTransportException.Category.RESPONSE_TOO_LARGE);
            }
            if (current instanceof McpTransportException stable) {
                return stable;
            }
            if (current instanceof SocketTimeoutException) {
                return new McpTransportException(McpTransportException.Category.TIMEOUT);
            }
            if (current instanceof UnknownHostException || current instanceof ConnectException) {
                return new McpTransportException(McpTransportException.Category.UNAVAILABLE);
            }
        }
        return new McpTransportException(McpTransportException.Category.UNAVAILABLE);
    }

    ScheduledFuture<?> scheduleCancellation(Runnable action, Duration delay) {
        if (cancellationScheduler == null || cancellationScheduler.isShutdown()) {
            return null;
        }
        try {
            return cancellationScheduler.schedule(action, Math.max(0, delay.toMillis()), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException rejected) {
            return null;
        }
    }

    @Override
    public void close() throws IOException {
        http.close();
        if (cancellationScheduler != null) {
            cancellationScheduler.shutdownNow();
        }
    }

    /** A request plus its live response stream; exactly one close is required by the parser. */
    final class Exchange implements Closeable {
        private final ActiveCall call;
        private final boolean notification;
        private final ScheduledFuture<?> timeout;
        private volatile boolean closed;

        private Exchange(ActiveCall call, boolean notification, ScheduledFuture<?> timeout) {
            this.call = call;
            this.notification = notification;
            this.timeout = timeout;
        }

        HttpUriRequestBase request() {
            return call.request;
        }

        CloseableHttpResponse response() {
            return call.response;
        }

        ActiveCall activeCall() {
            return call;
        }

        boolean notification() {
            return notification;
        }

        int status() {
            return call.response.getCode();
        }

        String contentType() {
            var header = call.response.getFirstHeader("Content-Type");
            return header == null ? "" : header.getValue().toLowerCase(Locale.ROOT);
        }

        String sessionHeader() {
            var header = call.response.getFirstHeader("Mcp-Session-Id");
            if (header == null) {
                return null;
            }
            String value = header.getValue();
            if (value == null
                    || value.isBlank()
                    || value.length() > 512
                    || value.indexOf('\r') >= 0
                    || value.indexOf('\n') >= 0) {
                throw new McpTransportException(McpTransportException.Category.PROTOCOL);
            }
            return value;
        }

        // PMD.CloseResource: the entity is owned by call.response and released when the exchange closes;
        // the body stream opened from it is closed by the try-with-resources below.
        @SuppressWarnings("PMD.CloseResource")
        byte[] readBoundedBody() throws IOException {
            HttpEntity entity = call.response.getEntity();
            if (entity == null) {
                return new byte[0];
            }
            long declared = entity.getContentLength();
            if (declared > properties.maxResponseBytes()) {
                throw new McpTransportException(McpTransportException.Category.RESPONSE_TOO_LARGE);
            }
            try (var in = new BoundedInputStream(entity.getContent(), properties.maxResponseBytes())) {
                return in.readAllBytes();
            }
        }

        // PMD.CloseResource: the entity belongs to call.response; the returned bounded stream is closed by
        // its caller (McpResponseHandling closes the reader built over it).
        @SuppressWarnings("PMD.CloseResource")
        BoundedInputStream openBoundedStream() throws IOException {
            HttpEntity entity = call.response.getEntity();
            if (entity == null) {
                throw new McpTransportException(McpTransportException.Category.PROTOCOL);
            }
            long declared = entity.getContentLength();
            if (declared > properties.maxResponseBytes()) {
                throw new McpTransportException(McpTransportException.Category.RESPONSE_TOO_LARGE);
            }
            return new BoundedInputStream(entity.getContent(), properties.maxResponseBytes());
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (timeout != null) {
                timeout.cancel(false);
            }
            call.close();
        }
    }

    static final class ActiveCall {
        private final long requestId;
        private final HttpUriRequestBase request;
        private volatile CloseableHttpResponse response;
        private volatile boolean timedOut;
        private volatile boolean cancelledByCaller;

        private ActiveCall(long requestId, HttpUriRequestBase request) {
            this.requestId = requestId;
            this.request = request;
        }

        long requestId() {
            return requestId;
        }

        void cancelAndClose() {
            cancelledByCaller = true;
            closeStreams();
        }

        void timeoutAndClose() {
            timedOut = true;
            closeStreams();
        }

        boolean timedOut() {
            return timedOut;
        }

        private void closeStreams() {
            // cancel() answers with a boolean and throws nothing; best effort that cannot fail.
            request.cancel();
            try (CloseableHttpResponse current = response) {
                // Closing releases the response body and its connection; a null response is skipped.
            } catch (IOException | RuntimeException ignored) {
                // Same reason.

                System.getLogger(McpHttpTransport.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", ignored);
            }
        }

        void closeStreamsQuietly() {
            closeStreams();
        }

        void close() {
            cancelAndClose();
        }
    }

    static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
