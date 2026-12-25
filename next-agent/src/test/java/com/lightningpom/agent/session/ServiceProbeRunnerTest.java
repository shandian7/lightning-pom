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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.ServiceProbe;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * One probe's answer and its bound, driven without a real service: TCP against a socket that is or is not
 * listening, HTTP against a local server that answers, refuses or says nothing, and a batch of probes run at
 * once so the shared client's concurrency is exercised rather than assumed.
 */
class ServiceProbeRunnerTest {

    @Test
    void noneIsHealthyAndTcpFollowsTheSocket() throws IOException {
        assertTrue(ServiceProbeRunner.probe(ServiceProbe.none()).healthy());

        try (ServerSocket listening = new ServerSocket(0)) {
            assertTrue(ServiceProbeRunner.probe(ServiceProbe.tcp(listening.getLocalPort(), 30, 3))
                    .healthy());
        }

        // A port nothing listens on: take a number, let the socket go, then ask it to connect.
        int closed;
        try (ServerSocket gone = new ServerSocket(0)) {
            closed = gone.getLocalPort();
        }
        ServiceProbeRunner.Outcome refused = ServiceProbeRunner.probe(ServiceProbe.tcp(closed, 30, 3));
        assertFalse(refused.healthy(), "a closed port is an unhealthy service");
        assertTrue(refused.detail() != null && !refused.detail().isBlank(), "the refusal carries a reason");
    }

    @Test
    void httpAccepts2xxAnd3xxAndRefuses4xx() throws IOException {
        HttpServer ok = server(204);
        try {
            int port = ok.getAddress().getPort();
            assertTrue(ServiceProbeRunner.probe(ServiceProbe.http(port, "/health", 30, 3))
                    .healthy());
        } finally {
            ok.stop(0);
        }

        HttpServer missing = server(404);
        try {
            int port = missing.getAddress().getPort();
            ServiceProbeRunner.Outcome refused = ServiceProbeRunner.probe(ServiceProbe.http(port, "/missing", 30, 3));
            assertFalse(refused.healthy(), "a 404 is the service saying no");
            assertTrue(refused.detail().contains("404"), "the status is the reason: " + refused.detail());
        } finally {
            missing.stop(0);
        }
    }

    @Test
    void aProbeThatOutlivesItsTimeoutAnswersUnhealthyInsteadOfHanging() {
        // A server that accepts and never answers: the probe must return at its deadline, not hold the caller.
        HttpServer silent = silentServer();
        try {
            long started = System.nanoTime();
            ServiceProbeRunner.Outcome outcome = ServiceProbeRunner.probe(
                    ServiceProbe.http(silent.getAddress().getPort(), "/slow", 30, 3));
            long elapsedMillis = (System.nanoTime() - started) / 1_000_000;
            assertFalse(outcome.healthy(), "no answer within the deadline is an unhealthy service");
            assertTrue(elapsedMillis < 30_000, "the probe waited " + elapsedMillis + "ms, far past its bound");
        } finally {
            silent.stop(0);
        }
    }

    @Test
    void manyProbesAtOnceEachGetTheirOwnAnswer() throws Exception {
        HttpServer ok = server(200);
        try {
            int port = ok.getAddress().getPort();
            int probes = 32;
            ExecutorService workers = Executors.newFixedThreadPool(probes);
            List<Future<ServiceProbeRunner.Outcome>> futures = new ArrayList<>();
            for (int index = 0; index < probes; index++) {
                futures.add(workers.submit(() -> ServiceProbeRunner.probe(ServiceProbe.http(port, "/batch", 30, 3))));
            }
            int healthy = 0;
            for (Future<ServiceProbeRunner.Outcome> future : futures) {
                if (future.get().healthy()) {
                    healthy++;
                }
            }
            workers.shutdownNow();
            assertEquals(probes, healthy, "every concurrent probe saw the same live service");
        } finally {
            ok.stop(0);
        }
    }

    private static HttpServer server(int status) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        return server;
    }

    /** Accepts connections and never responds, which is the shape a hung service presents. */
    private static HttpServer silentServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            // Daemon workers: a handler that never answers must not keep the test JVM alive at exit.
            ExecutorService workers = Executors.newCachedThreadPool(task -> {
                Thread worker = new Thread(task);
                worker.setDaemon(true);
                return worker;
            });
            server.setExecutor(workers);
            server.createContext("/", exchange -> {
                try {
                    Thread.sleep(Duration.ofMinutes(5).toMillis());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
            return server;
        } catch (IOException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
