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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The Gitee channel's credential discipline: the opt-in token rides the tags and releases reads when a
 * deployment configures one, and nothing at all rides them when it does not. The default posture is the
 * one the design started from - the platform holds no credential unless the operator says otherwise.
 */
class GiteeReleaseChannelTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void aConfiguredTokenRidesTheTagsAndReleasesReads() throws Exception {
        AtomicReference<String> tagsAuthorization = new AtomicReference<>();
        AtomicReference<String> releasesAuthorization = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v5/repos/owner/private/tags", exchange -> {
            tagsAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, "[{\"name\":\"v1.2.3\"}]");
        });
        server.createContext("/api/v5/repos/owner/private/releases", exchange -> {
            releasesAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(
                    exchange,
                    "[{\"tag_name\":\"v1.2.3\",\"body\":\"notes\",\"created_at\":\"2026-11-22T00:00:00Z\","
                            + "\"assets\":[{\"name\":\"lightningpom-agent-1.2.3.tar.gz\","
                            + "\"browser_download_url\":\"https://gitee.com/download/agent\"}]}]");
        });
        server.start();
        GiteeReleaseChannel channel = channelFor(server.getAddress().getPort(), "release-token");

        // latest() is the two-read path: tags first, then the releases list for the newest tag.
        var info = channel.latest("agent").orElseThrow();
        assertEquals("token release-token", tagsAuthorization.get());
        assertEquals("token release-token", releasesAuthorization.get());
        assertEquals("https://gitee.com/download/agent", info.downloadUrl());
    }

    @Test
    void aBlankTokenSendsNoAuthorizationHeaderAtAll() throws Exception {
        AtomicReference<String> tagsAuthorization = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v5/repos/owner/private/tags", exchange -> {
            tagsAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, "[{\"name\":\"v1.2.3\"}]");
        });
        server.createContext("/api/v5/repos/owner/private/releases", exchange -> respond(exchange, "[]"));
        server.start();
        GiteeReleaseChannel channel = channelFor(server.getAddress().getPort(), "");

        // The answer's emptiness is not the claim here; the tags read happening with no credential is.
        channel.latest("agent");
        assertNull(tagsAuthorization.get());
    }

    @Test
    void thePlatformComponentResolvesToTheControlPlaneAsset() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v5/repos/owner/private/tags", exchange -> respond(exchange, "[]"));
        server.createContext(
                "/api/v5/repos/owner/private/releases",
                exchange -> respond(
                        exchange,
                        "[{\"tag_name\":\"v1.2.3\",\"body\":\"notes\",\"created_at\":\"2026-11-22T00:00:00Z\","
                                + "\"assets\":[{\"name\":\"lightningpom-control-plane-1.2.3.tar.gz\","
                                + "\"browser_download_url\":\"https://gitee.com/download/cp\"}]}]"));
        server.start();
        GiteeReleaseChannel channel = channelFor(server.getAddress().getPort(), "");

        var info = channel.byVersion("platform", "1.2.3").orElseThrow();
        assertEquals("lightningpom-control-plane-1.2.3.tar.gz", info.packageName());
        assertTrue(channel.byVersion("nonsense", "1.2.3").isEmpty());
    }

    /** The package-private test seam: same 127.0.0.1:port shape as the real API root. */
    private GiteeReleaseChannel channelFor(int port, String token) {
        return new GiteeReleaseChannel(
                "http://127.0.0.1:" + port + "/api/v5/repos/",
                HttpClient.newHttpClient(),
                "owner/private",
                Duration.ofSeconds(5),
                token,
                100);
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
