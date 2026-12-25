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
package com.lightningpom.agent.session;

import com.lightningpom.protocol.ServiceProbe;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One probe, one answer. TCP opens and closes a socket on the loopback address; HTTP sends one GET and
 * accepts 2xx/3xx. Both are bounded by {@link ServiceProbe#TIMEOUT_MILLIS}; nothing here runs a command, reads a
 * body or follows a redirect, so a probe cannot become a second scripting or egress surface.
 *
 * <p>The target is always loopback: the service runs on this machine, and a probe aimed at an arbitrary host
 * would make the control plane an SSRF hop.
 */
final class ServiceProbeRunner {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(ServiceProbe.TIMEOUT_MILLIS))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private ServiceProbeRunner() {}

    record Outcome(boolean healthy, String detail) {}

    static Outcome probe(ServiceProbe probe) {
        try {
            return switch (probe.kind()) {
                case NONE -> new Outcome(true, null);
                case TCP -> tcp(probe.port());
                case HTTP -> http(probe.port(), probe.path());
            };
        } catch (RuntimeException failure) {
            return new Outcome(false, bounded(failure));
        }
    }

    private static Outcome tcp(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), ServiceProbe.TIMEOUT_MILLIS);
            return new Outcome(true, null);
        } catch (IOException refused) {
            return new Outcome(false, bounded(refused));
        }
    }

    private static Outcome http(int port, String path) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofMillis(ServiceProbe.TIMEOUT_MILLIS))
                .GET()
                .build();
        CompletableFuture<HttpResponse<Void>> answer = HTTP.sendAsync(request, HttpResponse.BodyHandlers.discarding());
        try {
            int status = answer.get(ServiceProbe.TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                    .statusCode();
            // A redirect is an answer from the service, not a failure of it; 4xx/5xx are the service saying no.
            return status < 400 ? new Outcome(true, null) : new Outcome(false, "http " + status);
        } catch (TimeoutException _) {
            answer.cancel(true);
            return new Outcome(false, "http probe timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            answer.cancel(true);
            return new Outcome(false, "http probe interrupted");
        } catch (ExecutionException failed) {
            return new Outcome(false, bounded(failed.getCause() == null ? failed : failed.getCause()));
        }
    }

    private static String bounded(Throwable failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            message = failure.getClass().getSimpleName();
        }
        String text = failure.getClass().getSimpleName() + ": " + message;
        return text.length() <= 256 ? text : text.substring(0, 256);
    }
}
