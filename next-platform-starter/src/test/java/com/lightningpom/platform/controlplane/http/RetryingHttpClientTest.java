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
package com.lightningpom.platform.controlplane.http;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The bounded retry the platform's idempotent reads make outbound.
 *
 * <p>Three promises are worth a test each: a GET that fails once is answered rather than surfaced, a refusal
 * that repeating cannot change ends the attempt instead of starting another one, and a peer that never stops
 * writing cannot exhaust the heap before the size is noticed.
 */
class RetryingHttpClientTest {

    /** A one-thread HTTP server that answers from a queue and counts the connections it accepted. */
    private static final class StubHttpServer implements AutoCloseable {
        private final ServerSocket socket;
        private final Thread acceptThread;
        private final Queue<String> responses = new ConcurrentLinkedQueue<>();
        private final AtomicInteger connections = new AtomicInteger();
        private final java.util.concurrent.atomic.AtomicReference<String> lastRequest =
                new java.util.concurrent.atomic.AtomicReference<>("");
        private volatile boolean running = true;

        StubHttpServer(String... responses) {
            try {
                this.socket = new ServerSocket();
                this.socket.bind(new InetSocketAddress("127.0.0.1", 0));
            } catch (IOException bound) {
                throw new UncheckedIOException(bound);
            }
            for (String response : responses) {
                this.responses.add(response);
            }
            this.acceptThread = new Thread(this::serve, "stub-http");
            this.acceptThread.start();
        }

        URI uri(String path) {
            return URI.create("http://127.0.0.1:" + socket.getLocalPort() + path);
        }

        int connections() {
            return connections.get();
        }

        String lastRequest() {
            return lastRequest.get();
        }

        private void serve() {
            while (running) {
                try (Socket client = socket.accept()) {
                    connections.incrementAndGet();
                    BufferedReader in =
                            new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                    StringBuilder request = new StringBuilder();
                    String line;
                    while ((line = in.readLine()) != null && !line.isEmpty()) {
                        request.append(line).append('\n');
                    }
                    lastRequest.set(request.toString());
                    String response = responses.poll();
                    if (response == null) {
                        response = status(500);
                    }
                    client.getOutputStream().write(response.getBytes(StandardCharsets.UTF_8));
                    client.getOutputStream().flush();
                } catch (IOException closed) {
                    if (running) {
                        throw new UncheckedIOException(closed);
                    }
                }
            }
        }

        @Override
        public void close() throws IOException {
            running = false;
            socket.close();
            acceptThread.interrupt();
        }
    }

    private static String ok(String body) {
        return "HTTP/1.1 200 OK\r\nContent-Length: " + body.getBytes(StandardCharsets.UTF_8).length
                + "\r\nConnection: close\r\n\r\n" + body;
    }

    private static String status(int code) {
        return "HTTP/1.1 " + code + " Answer\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
    }

    private static RetryingHttpClient fastRetries() {
        // A one-millisecond backoff keeps the test off the wall clock; the jittered schedule itself is not
        // what these cases are about.
        return new RetryingHttpClient(HttpClient.newHttpClient(), 3, Duration.ofMillis(1));
    }

    @Test
    void returnsTheBodyOfA2xxAnswer() throws Exception {
        try (StubHttpServer server = new StubHttpServer(ok("hello"))) {
            byte[] body = fastRetries().get(server.uri("/read"), Duration.ofSeconds(5), Map.of(), 1_000);
            assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8), body);
            assertEquals(1, server.connections());
        }
    }

    @Test
    void retriesAServerErrorAndReturnsTheSecondAnswer() throws Exception {
        try (StubHttpServer server = new StubHttpServer(status(500), ok("hello"))) {
            byte[] body = fastRetries().get(server.uri("/read"), Duration.ofSeconds(5), Map.of(), 1_000);
            assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8), body);
            assertEquals(2, server.connections());
        }
    }

    @Test
    void honoursARateLimitsRetryAfterOfZeroSeconds() throws Exception {
        String rateLimited = "HTTP/1.1 429 Too Many Requests\r\nRetry-After: 0\r\nContent-Length: 0\r\n"
                + "Connection: close\r\n\r\n";
        try (StubHttpServer server = new StubHttpServer(rateLimited, ok("hello"))) {
            byte[] body = fastRetries().get(server.uri("/read"), Duration.ofSeconds(5), Map.of(), 1_000);
            assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8), body);
            assertEquals(2, server.connections());
        }
    }

    @Test
    void aRefusalRepeatingCannotChangeEndsTheAttempt() throws Exception {
        try (StubHttpServer server = new StubHttpServer(status(404))) {
            RetryingHttpClient client = fastRetries();
            assertThrows(
                    IOException.class, () -> client.get(server.uri("/read"), Duration.ofSeconds(5), Map.of(), 1_000));
            assertEquals(1, server.connections());
        }
    }

    @Test
    void givesUpAfterTheBoundedNumberOfAttempts() throws Exception {
        try (StubHttpServer server = new StubHttpServer(status(500))) {
            RetryingHttpClient client = fastRetries();
            assertThrows(
                    IOException.class, () -> client.get(server.uri("/read"), Duration.ofSeconds(5), Map.of(), 1_000));
            assertEquals(3, server.connections());
        }
    }

    @Test
    void refusesABodyThatOutgrowsTheCeilingWhileItArrives() throws Exception {
        char[] chars = new char[2_048];
        java.util.Arrays.fill(chars, 'x');
        String oversized = ok(new String(chars));
        try (StubHttpServer server = new StubHttpServer(oversized)) {
            RetryingHttpClient client = fastRetries();
            assertThrows(
                    IOException.class, () -> client.get(server.uri("/read"), Duration.ofSeconds(5), Map.of(), 1_000));
        }
    }

    @Test
    void sendsTheHeadersItWasGiven() throws Exception {
        try (StubHttpServer server = new StubHttpServer(ok("hello"))) {
            fastRetries().get(server.uri("/read"), Duration.ofSeconds(5), Map.of("accept", "text/plain"), 1_000);
            assertTrue(server.lastRequest().toLowerCase().contains("accept: text/plain"), server.lastRequest());
        }
    }
}
