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
package com.lightningpom.gateway.routing;

import static org.springframework.http.HttpHeaders.CONTENT_LENGTH;

import com.lightningpom.gateway.routing.GatewayRouteRegistry.Target;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Forwards an API call the route table named to the service that owns it, as a stream rather than a buffer.
 *
 * <p>Everything about the hop is pass-through: the session cookie and the CSRF header travel so the owning service
 * restores the same principal the edge authenticated, the method and query go unchanged, and the answer's status,
 * headers and body come back in the same order. The body is copied as bytes, never held: a console download can be
 * hundreds of megabytes and a log stream never ends, and buffering either would turn the edge into the limit.
 *
 * <p>The hop fails as a 502 with the contract's two fields. A client that cannot reach the platform gets
 * {@code unreachable}; one that reached it and was routed to a service that is down gets this, which is the honest
 * reading - the edge did its part.
 */
public final class GatewayProxyFilter extends OncePerRequestFilter {

    /** Hop-by-hop and container-owned headers, which a forwarder must set for itself. */
    private static final Set<String> STRIPPED =
            Set.of("host", "content-length", "connection", "transfer-encoding", "upgrade", "expect", "keep-alive");

    /** Cross-site handshake headers, which belong to the browser and edge rather than to the owning service. */
    private static final Set<String> ORIGIN_BOUND = Set.of("origin", "sec-websocket-key", "sec-websocket-protocol");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final GatewayRouteRegistry routes;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public GatewayProxyFilter(GatewayRouteRegistry routes) {
        this.routes = routes;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        Optional<Target> target = routes.targetFor(path);
        if (target.isEmpty() || routes.isWebSocketPath(path)) {
            chain.doFilter(request, response);
            return;
        }
        forward(request, response, target.get());
    }

    private void forward(HttpServletRequest request, HttpServletResponse response, Target target) throws IOException {
        String query = request.getQueryString();
        URI uri = URI.create(target.baseUrl() + path(request) + (query == null ? "" : "?" + query));

        HttpRequest.Builder upstream =
                HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(5)).method(request.getMethod(), bodyOf(request));
        copyRequestHeaders(request, upstream);

        HttpResponse<InputStream> answer;
        try {
            answer = http.send(upstream.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            refuse(response, HttpServletResponse.SC_BAD_GATEWAY, "the forwarded request was interrupted");
            return;
        } catch (RuntimeException unreachable) {
            refuse(response, HttpServletResponse.SC_BAD_GATEWAY, "the service behind this route could not be reached");
            return;
        }

        response.setStatus(answer.statusCode());
        answer.headers().map().forEach((name, values) -> {
            if (!STRIPPED.contains(name.toLowerCase(Locale.ROOT)) && !CONTENT_LENGTH.equalsIgnoreCase(name)) {
                values.forEach(value -> response.addHeader(name, value));
            }
        });
        try (InputStream body = answer.body()) {
            body.transferTo(response.getOutputStream());
            response.flushBuffer();
        }
    }

    /** Reads a body only where one can exist; a GET with a chunked zero-length body buys nothing. */
    private static HttpRequest.BodyPublisher bodyOf(HttpServletRequest request) {
        String method = request.getMethod();
        if (!"POST".equals(method) && !"PUT".equals(method) && !"PATCH".equals(method)) {
            return HttpRequest.BodyPublishers.noBody();
        }
        return BodyPublishers.ofInputStream(() -> requestBody(request));
    }

    /** The servlet body, which is read only when the hop subscribes - after the request has been fully set up. */
    private static InputStream requestBody(HttpServletRequest request) {
        try {
            return request.getInputStream();
        } catch (IOException refused) {
            throw new UncheckedIOException(refused);
        }
    }

    /** Everything the owning service needs to authorize the caller: cookie, CSRF header, type and accept. */
    private static void copyRequestHeaders(HttpServletRequest request, HttpRequest.Builder upstream) {
        Enumeration<String> names = request.getHeaderNames();
        while (names.hasMoreElements()) {
            String name = names.nextElement();
            if (STRIPPED.contains(name.toLowerCase(Locale.ROOT))
                    || ORIGIN_BOUND.contains(name.toLowerCase(Locale.ROOT))) {
                continue;
            }
            Enumeration<String> values = request.getHeaders(name);
            while (values.hasMoreElements()) {
                upstream.header(name, values.nextElement());
            }
        }
    }

    private static String path(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null ? "" : uri;
    }

    private static void refuse(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("utf-8");
        response.getWriter().write(JSON.writeValueAsString(new ErrorView(message, "SERVICE_UNREACHABLE")));
    }

    /** The contract's two-field document, shared with every other refusal. */
    private record ErrorView(String error, String code) {}
}
