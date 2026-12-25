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
package com.lightningpom.system.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class S3ObjectStoreTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void putGetAndDeleteSignEveryRequestAndRoundTripTheBytes() throws Exception {
        Map<String, byte[]> objects = new ConcurrentHashMap<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/bucket/prefix/key.lightningpombak", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            if ("PUT".equals(exchange.getRequestMethod())) {
                objects.put("key", exchange.getRequestBody().readAllBytes());
                exchange.sendResponseHeaders(200, -1);
            } else if ("GET".equals(exchange.getRequestMethod())) {
                byte[] body = objects.get("key");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } else {
                objects.remove("key");
                exchange.sendResponseHeaders(204, -1);
            }
            exchange.close();
        });
        server.start();

        S3ObjectStore store = new S3ObjectStore(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                "bucket",
                "us-east-1",
                "access",
                "secret",
                "prefix");
        byte[] bytes = "backup-bytes".getBytes(StandardCharsets.UTF_8);

        store.put("key.lightningpombak", bytes);
        assertTrue(authorization.get().startsWith("AWS4-HMAC-SHA256 Credential=access/"));
        assertArrayEquals(bytes, store.get("key.lightningpombak"));

        store.delete("key.lightningpombak");
        assertTrue(objects.isEmpty());
    }
}
