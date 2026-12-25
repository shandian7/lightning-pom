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
package com.lightningpom.system.controlplane.upgrade;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.system.ReleaseChannelException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The download hop's credential discipline (the private-repository shape measured against the real
 * gitee.com chain: one authenticated 302 from the release host, then the storage host serves the bytes
 * with no credential of ours). The token rides the first hop and any hop that stays on the same
 * authority; a cross-host hop carries nothing of ours; the chain cannot loop forever.
 */
class ReleaseFetcherRedirectTest {

    private HttpServer server;
    private HttpServer secondServer;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
        if (secondServer != null) {
            secondServer.stop(0);
        }
    }

    @Test
    void aSameHostRedirectReSendsTheCredentialAndStillDeliversTheBytes(@TempDir Path dir) throws Exception {
        AtomicReference<String> firstAuthorization = new AtomicReference<>();
        AtomicReference<String> secondAuthorization = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/pkg", exchange -> {
            firstAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            // A relative Location, the way a few hosts answer: resolution is the fetcher's job.
            redirect(exchange, "/real");
        });
        server.createContext("/real", exchange -> {
            secondAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, "package-bytes");
        });
        server.start();
        ReleaseFetcher fetcher = fetcher("download-token");

        Path target = dir.resolve("a.tar.gz");
        fetcher.download("http://127.0.0.1:" + server.getAddress().getPort() + "/pkg", target);

        assertEquals("token download-token", firstAuthorization.get());
        assertEquals("token download-token", secondAuthorization.get());
        assertArrayEquals("package-bytes".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(target));
    }

    @Test
    void aCrossHostHopCarriesNoCredential(@TempDir Path dir) throws Exception {
        AtomicReference<String> firstAuthorization = new AtomicReference<>();
        AtomicReference<String> elsewhereAuthorization = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/pkg", exchange -> {
            firstAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            // A different port is a different authority - the shape the real chain has when the storage
            // host (foruda.gitee.com) answers the second hop.
            redirect(exchange, "http://127.0.0.1:" + elsewhere().getAddress().getPort() + "/real");
        });
        secondServer = elsewhere();
        secondServer.createContext("/real", exchange -> {
            elsewhereAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, "storage-bytes");
        });
        server.start();
        secondServer.start();
        ReleaseFetcher fetcher = fetcher("download-token");

        Path target = dir.resolve("b.tar.gz");
        fetcher.download("http://127.0.0.1:" + server.getAddress().getPort() + "/pkg", target);

        assertEquals("token download-token", firstAuthorization.get());
        assertNull(elsewhereAuthorization.get());
        assertArrayEquals("storage-bytes".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(target));
    }

    @Test
    void aBlankTokenSendsNoHeaderAndServesPlainBytes(@TempDir Path dir) throws Exception {
        AtomicReference<String> authorization = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/pkg", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, "plain-bytes");
        });
        server.start();
        ReleaseFetcher fetcher = new ReleaseFetcher(HttpClient.newHttpClient(), Duration.ofSeconds(5));

        Path target = dir.resolve("c.tar.gz");
        fetcher.download("http://127.0.0.1:" + server.getAddress().getPort() + "/pkg", target);

        assertNull(authorization.get());
        assertArrayEquals("plain-bytes".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(target));
    }

    @Test
    void aRedirectLoopIsRefusedRatherThanFollowedForever(@TempDir Path dir) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/pkg", exchange -> redirect(exchange, "/pkg"));
        server.start();
        ReleaseFetcher fetcher = fetcher("download-token");

        ReleaseChannelException refused = assertThrows(
                ReleaseChannelException.class,
                () -> fetcher.download(
                        "http://127.0.0.1:" + server.getAddress().getPort() + "/pkg", dir.resolve("d.tar.gz")));
        assertEquals("the package download redirected more than 3 times", refused.getMessage());
    }

    private ReleaseFetcher fetcher(String token) {
        return new ReleaseFetcher(HttpClient.newHttpClient(), Duration.ofSeconds(5), token);
    }

    /** Deferred so the second stub can be created inside the test, after the first one chose its port. */
    private HttpServer elsewhere() throws IOException {
        if (secondServer == null) {
            secondServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        }
        return secondServer;
    }

    private static void redirect(HttpExchange exchange, String location) throws IOException {
        exchange.getResponseHeaders().add("Location", location);
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
