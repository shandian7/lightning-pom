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
package com.lightningpom.contract.cluster;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.audit.AuditServiceApplication;
import com.lightningpom.contract.ConsoleClient;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.identity.IdentityAccessApplication;
import com.lightningpom.observability.ObservabilityApplication;
import com.lightningpom.pipeline.PipelineBuildApplication;
import com.lightningpom.platform.infra.jdbc.abort.JdbcCommandAbortStore;
import com.lightningpom.platform.infra.jdbc.abort.JdbcRunningCommandStore;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import com.lightningpom.session.SessionPaths;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What revocation has to mean when the machine is connected at the moment you revoke it, across the split
 * services: observability owns the roster row, asset-operations owns dispatch, and the gateway holds the live
 * socket. The edge forwards the DELETE from the console to observability, which closes the socket through the
 * gateway's internal door.
 *
 * <p>This test drives the real outbound websocket and checks all three consequences in order -- the socket is
 * closed, the key cannot open another session, and a command is refused even if a caller tries anyway.
 */
@Tag("standalone-delivery")
class AgentRevocationClusterIT {

    private static final String LOGIN = "cluster-owner";
    private static final String PASSWORD = "cluster-secret-1";
    private static final String JAVA_BINARY =
            ProcessHandle.current().info().command().orElse("java");
    private static final FrameCodec CODEC = new FrameCodec();

    @Test
    void revokingAnOnlineAgentClosesItsSessionAndRefusesItsKeyAfterwards() throws Exception {
        ConsoleClient console = signIn();
        String name = "web-revoked-" + UUID.randomUUID().toString().substring(0, 8);
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        String secret = mintCode(console, name);
        String agentId = enroll(name, secret, publicKey.toHex());
        URI endpoint = endpoint();

        AgentSessionClient agent = new AgentSessionClient(endpoint, name, publicKey, pair.getPrivate());
        HelloAck ack = agent.connect(Duration.ofSeconds(15));
        assertEquals(agentId, ack.credentialId());

        HttpResponse<String> revoked = console.write("DELETE", "/api/v1/agents/" + agentId, null);
        assertEquals(200, revoked.statusCode(), revoked.body());
        assertEquals(
                Boolean.TRUE,
                JsonPath.read(revoked.body(), "$.revokedAtEpochMillis") != null,
                "the returned row does not carry the revocation: " + revoked.body());

        ExecutorService waiter = Executors.newSingleThreadExecutor(
                Thread.ofPlatform().name("revocation-waiter").factory());
        try {
            waiter.submit(agent::awaitSessionEnd).get(5, TimeUnit.SECONDS);
        } finally {
            waiter.shutdownNow();
        }
        agent.close();

        HttpResponse<String> dispatch = dispatch(console, agentId);
        assertEquals(503, dispatch.statusCode(), dispatch.body());
        assertTrue(dispatch.body().contains("AGENT_UNREACHABLE"), dispatch.body());

        try (AgentSessionClient reconnect = new AgentSessionClient(endpoint, name, publicKey, pair.getPrivate())) {
            IllegalStateException refusal =
                    assertThrows(IllegalStateException.class, () -> reconnect.connect(Duration.ofSeconds(10)));
            assertTrue(
                    (refusal + " / " + refusal.getCause()).contains("rejected"),
                    "expected the revoked key to be refused, got: " + refusal);
        }

        HttpResponse<String> trail = console.get("/api/v1/audit/trail?limit=100");
        assertEquals(200, trail.statusCode(), trail.body());
        assertTrue(
                trail.body().contains("\"action\":\"agent.revoke\""),
                "revocation is an event with an author: " + trail.body());
        assertTrue(trail.body().contains(agentId), "the revocation trail does not name the machine: " + trail.body());

        HttpResponse<String> health = console.get("/api/v1/audit/health");
        assertEquals(200, health.statusCode(), health.body());
        assertEquals(
                Boolean.TRUE,
                JsonPath.read(health.body(), "$.intact"),
                "the audit chains across services did not verify: " + health.body());
    }

    /**
     * A socket that opened and sent HELLO but has not answered the challenge yet is still a live pending
     * handshake at the gateway; revoking the key must close it rather than waiting for a session that will never
     * activate.
     */
    @Test
    void revokingAnAgentClosesAPendingHandshake() throws Exception {
        ConsoleClient console = signIn();
        String name = "web-pending-" + UUID.randomUUID().toString().substring(0, 8);
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        String secret = mintCode(console, name);
        String agentId = enroll(name, secret, publicKey.toHex());

        PendingListener listener = new PendingListener();
        WebSocket socket = HttpClient.newHttpClient()
                .newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .buildAsync(endpoint(), listener)
                .join();
        try {
            socket.sendText(
                            CODEC.encode(
                                    ProtocolVersion.CURRENT,
                                    MsgType.HELLO,
                                    1,
                                    Instant.now(),
                                    new Hello(ProtocolVersion.CURRENT, name, publicKey, "1.0.0", List.of())),
                            true)
                    .join();
            Challenge challenge = listener.challenge.get(10, TimeUnit.SECONDS);
            assertFalse(challenge.sessionId().isBlank());

            HttpResponse<String> revoked = console.write("DELETE", "/api/v1/agents/" + agentId, null);
            assertEquals(200, revoked.statusCode(), revoked.body());

            listener.closed.get(15, TimeUnit.SECONDS);
        } finally {
            socket.abort();
        }
    }

    @Test
    void anObserverCannotRevokeAnything() throws Exception {
        ConsoleClient observer = observerAccount();

        HttpResponse<String> refused = observer.write("DELETE", "/api/v1/agents/" + UUID.randomUUID(), null);

        assertEquals(403, refused.statusCode(), refused.body());
        assertTrue(refused.body().contains("FORBIDDEN"), refused.body());
    }

    private String enroll(String name, String secret, String publicKeyHex) throws Exception {
        HttpResponse<String> answer = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(ClusterHolder.edge + SessionPaths.AGENT_ENROLLMENT))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString("{\"code\":\"" + secret
                                        + "\",\"publicKey\":\"" + publicKeyHex + "\",\"agentVersion\":\"1.0.0\"}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(201, answer.statusCode(), answer.body());
        return JsonPath.read(answer.body(), "$.agentId");
    }

    private static HttpResponse<String> dispatch(ConsoleClient console, String agentId) throws Exception {
        return console.post(
                "/api/v1/agents/" + agentId + "/commands",
                "{\"argv\":[\"" + JAVA_BINARY + "\",\"-version\"],\"timeoutMillis\":5000,\"environment\":{}}");
    }

    private static String mintCode(ConsoleClient client, String agentName) throws Exception {
        HttpResponse<String> response =
                client.post("/api/v1/enrollment-codes", "{\"agentName\":\"" + agentName + "\",\"ttlSeconds\":600}");
        assertEquals(201, response.statusCode(), response.body());
        return ConsoleClient.field(response.body(), "code");
    }

    /**
     * A member whose only role is the built-in observer. The observer holds no write actions, so the revocation
     * route has to refuse it before it ever looks at a roster row.
     */
    private static ConsoleClient observerAccount() throws Exception {
        ConsoleClient admin = signIn();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String login = "observer-" + suffix;
        HttpResponse<String> created = admin.post(
                "/api/v1/users",
                "{\"loginName\":\"" + login + "\",\"displayName\":\"Observer\","
                        + "\"password\":\"member-initial-1\",\"roles\":[\"OBSERVER\"]}");
        assertEquals(201, created.statusCode(), created.body());

        ConsoleClient member = new ConsoleClient(ClusterHolder.edge);
        assertEquals(200, member.signIn(login, "member-initial-1").statusCode());
        HttpResponse<String> rotated = member.write(
                "POST",
                "/api/v1/session/password",
                "{\"current\":\"member-initial-1\",\"newPassword\":\"member-secret-12\"}");
        assertEquals(204, rotated.statusCode(), rotated.body());
        return member;
    }

    private static ConsoleClient signIn() throws Exception {
        ConsoleClient client = new ConsoleClient(ClusterHolder.edge);
        assertEquals(200, client.signIn(LOGIN, PASSWORD).statusCode());
        return client;
    }

    private static URI endpoint() {
        return URI.create("ws://127.0.0.1:" + ClusterHolder.gatewayPort + SessionPaths.AGENT_SESSION);
    }

    /** A raw agent socket that sends HELLO, receives the challenge, and never answers it. */
    private static final class PendingListener implements WebSocket.Listener {
        private final CompletableFuture<Challenge> challenge = new CompletableFuture<>();
        private final CompletableFuture<Void> closed = new CompletableFuture<>();
        private final StringBuilder text = new StringBuilder();

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            synchronized (text) {
                text.append(data);
                if (!last) {
                    webSocket.request(1);
                    return null;
                }
                String json = text.toString();
                text.setLength(0);
                try {
                    DecodedFrame frame = CODEC.decode(json);
                    if (frame.type() == MsgType.CHALLENGE) {
                        challenge.complete(CODEC.body(frame, Challenge.class));
                    }
                } catch (RuntimeException malformed) {
                    challenge.completeExceptionally(malformed);
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(null);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            challenge.completeExceptionally(error);
            closed.completeExceptionally(error);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class SharedCommandState {

        @Bean
        RunningCommandStore runningCommandStore(JdbcTemplate jdbc) {
            return new JdbcRunningCommandStore(jdbc);
        }

        @Bean
        CommandAbortStore commandAbortStore(JdbcTemplate jdbc) {
            return new JdbcCommandAbortStore(jdbc);
        }
    }

    static final class ClusterHolder {

        static final ServiceCluster cluster;
        static final String edge;
        static final int gatewayPort;

        static {
            try {
                cluster = ServiceCluster.empty();
                cluster.reserve(
                        "access-gateway",
                        "identity-access",
                        "asset-operations",
                        "pipeline-build",
                        "observability",
                        "audit-service");
                cluster.start(
                        "access-gateway", AccessGatewayApplication.class, new Class<?>[] {SharedCommandState.class});
                cluster.start(
                        "identity-access",
                        IdentityAccessApplication.class,
                        "--lightningpom.security.bootstrap-admin-login=" + LOGIN,
                        "--lightningpom.security.bootstrap-admin-password=" + PASSWORD);
                cluster.start(
                        "asset-operations", AssetOperationsApplication.class, new Class<?>[] {SharedCommandState.class
                        });
                cluster.start("pipeline-build", PipelineBuildApplication.class);
                cluster.start("observability", ObservabilityApplication.class);
                cluster.start("audit-service", AuditServiceApplication.class);
            } catch (Exception failure) {
                throw new IllegalStateException("the agent revocation contract cluster did not start", failure);
            }
            edge = cluster.baseUrl("access-gateway");
            gatewayPort = Integer.parseInt(edge.substring(edge.lastIndexOf(':') + 1));
            Runtime.getRuntime()
                    .addShutdownHook(new Thread(cluster::close, "agent-revocation-contract-cluster-shutdown"));
        }
    }
}
