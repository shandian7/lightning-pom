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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.agent.AgentDaemon;
import com.lightningpom.agent.AgentSettings;
import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.audit.AuditServiceApplication;
import com.lightningpom.contract.ConsoleClient;
import com.lightningpom.controlplane.session.ProgressWatch;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.FilePushGateway.FilePush;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.gateway.controlplane.session.CancelWatch;
import com.lightningpom.gateway.controlplane.session.WebSocketFilePushGateway;
import com.lightningpom.identity.IdentityAccessApplication;
import com.lightningpom.pipeline.PipelineBuildApplication;
import com.lightningpom.platform.infra.jdbc.transfer.JdbcTransferLedger;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileOpenAck;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.session.SessionPaths;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * A file crossing the edge and a real agent's WebSocket session, through the operator's own routes.
 *
 * <p>The machine enrolls itself with the shipped one-time-code flow, exactly as a fresh host would; the daemon
 * holds the outbound session; the push is the console's {@code POST /api/v1/agents/{id}/files} upload - the edge
 * forwards it to asset-operations, which drives the agent's file gateway - and the read-back is
 * {@code GET /api/v1/agents/{id}/files/content}. Nothing here is an autowired bean, so the assertion covers the
 * routing table, the internal token door and the three-process handshake, not only the protocol records.
 *
 * <p>Two directions fail differently and both matter: a push the far end refuses must leave the old file alone,
 * and a pull that cannot verify must not publish.
 */
@Tag("standalone-delivery")
class FileTransferClusterIT {

    private static final String LOGIN = "cluster-owner";
    private static final String PASSWORD = "cluster-secret-1";

    private static final byte[] CONTENT = "lightningpom file transfer over the agent's outbound session\n"
            .repeat(200)
            .getBytes(StandardCharsets.UTF_8);

    @Test
    void aPushThroughTheEdgeLandsTheFileInsideTheRootTheAgentExposed(@TempDir Path agentHome) throws Exception {
        Machine machine = enrollWithFiles(agentHome);
        try (AutoCloseable daemon = machine.daemon()) {
            HttpResponse<String> pushed = push(machine, "deploy.txt", CONTENT, false);
            assertEquals(200, pushed.statusCode(), pushed.body());

            assertArrayEquals(
                    CONTENT,
                    Files.readAllBytes(machine.root().resolve("deploy.txt")),
                    "the delivered file must be byte-identical to the source");

            HttpResponse<byte[]> readBack = download(machine, "deploy.txt");
            assertEquals(200, readBack.statusCode(), new String(readBack.body(), StandardCharsets.UTF_8));
            assertArrayEquals(CONTENT, readBack.body(), "and the console reads the same bytes back");
        }
    }

    /**
     * A push that would replace an existing file is refused by the far end unless the caller says otherwise -
     * and the refusal has to leave the old bytes exactly where they were.
     */
    @Test
    void replacingAnExistingFileNeedsToBeSaidOutLoudOverTheWire(@TempDir Path agentHome) throws Exception {
        Machine machine = enrollWithFiles(agentHome);
        Files.write(machine.root().resolve("deploy.txt"), "the old content".getBytes(StandardCharsets.UTF_8));
        try (AutoCloseable daemon = machine.daemon()) {
            HttpResponse<String> refused = push(machine, "deploy.txt", CONTENT, false);
            assertTrue(refused.statusCode() >= 400, "the far end should have refused: " + refused.body());
            assertEquals(
                    "the old content",
                    Files.readString(machine.root().resolve("deploy.txt")),
                    "a refused push must leave the existing file exactly as it was");

            HttpResponse<String> replaced = push(machine, "deploy.txt", CONTENT, true);
            assertEquals(200, replaced.statusCode(), replaced.body());
            assertArrayEquals(CONTENT, Files.readAllBytes(machine.root().resolve("deploy.txt")));
        }
    }

    /**
     * The path is checked by the agent rather than by the sender, so an escaping relative path has to be
     * refused at the far end, and it must leave nothing outside the root.
     */
    @Test
    void aPathThatClimbsOutOfTheRootIsRefusedByTheAgent(@TempDir Path agentHome) throws Exception {
        Machine machine = enrollWithFiles(agentHome);
        try (AutoCloseable daemon = machine.daemon()) {
            HttpResponse<String> refused = push(machine, "../escaped.txt", CONTENT, false);
            assertTrue(
                    refused.statusCode() >= 400, "the agent should have refused the escaping path: " + refused.body());
            assertTrue(refused.body().contains(".."), refused.body());
        }
        assertFalse(Files.exists(agentHome.resolve("escaped.txt")), "nothing may land outside the root");
        assertFalse(Files.exists(machine.root().resolve("escaped.txt")));
    }

    /**
     * The pull direction checks the path at the agent too: the control plane must not read a file outside the
     * root, and the refusal has to come back as a status rather than as the file's bytes.
     */
    @Test
    void downloadRefusesToReadAnythingOutsideTheExposedRoot(@TempDir Path agentHome) throws Exception {
        String outside = "secret-" + UUID.randomUUID().toString().substring(0, 8) + ".txt";
        Files.write(agentHome.resolve(outside), CONTENT);
        Machine machine = enrollWithFiles(agentHome);
        try (AutoCloseable daemon = machine.daemon()) {
            HttpResponse<byte[]> refused = download(machine, "../" + outside);
            String body = new String(refused.body(), StandardCharsets.UTF_8);
            assertTrue(refused.statusCode() >= 400, "the agent should have refused the escaping pull: " + body);
            assertTrue(body.contains(".."), body);
        }
    }

    @Test
    void aPullForAFileThatIsNotThereIsAnsweredRatherThanHanging(@TempDir Path agentHome) throws Exception {
        Machine machine = enrollWithFiles(agentHome);
        try (AutoCloseable daemon = machine.daemon()) {
            HttpResponse<byte[]> refused = download(machine, "never-written.txt");
            String body = new String(refused.body(), StandardCharsets.UTF_8);
            assertEquals(404, refused.statusCode(), body);
            assertTrue(body.contains("no such file"), body);
        }
    }

    /**
     * An agent that never advertised the capability ignores frames it does not understand, so the control
     * plane has to refuse first. The raw session here connects with the shipped client and no file roots,
     * exactly like a machine that was started without any {@code apps=...} spec.
     */
    @Test
    void anAgentWithoutFileRootsIsRefusedBeforeAnyBytesAreSent(@TempDir Path agentHome) throws Exception {
        ConsoleClient console = signIn();
        String name = "web-nofiles-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(console, name);
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        enrollRaw(secret, publicKey.toHex());
        String agentId = awaitAgentId(name);

        URI endpoint = URI.create("ws://127.0.0.1:" + ClusterHolder.gatewayPort + SessionPaths.AGENT_SESSION);
        try (AgentSessionClient agent = new AgentSessionClient(endpoint, name, publicKey, pair.getPrivate())) {
            agent.connect(Duration.ofSeconds(15));
            Machine machine = new Machine(console, () -> {}, ClusterHolder.edge, agentId, agentHome);
            HttpResponse<String> refused = push(machine, "deploy.txt", CONTENT, false);
            assertEquals(400, refused.statusCode(), refused.body());
            assertTrue(refused.body().contains("did not advertise the files capability"), refused.body());
        }
        assertFalse(Files.exists(agentHome.resolve("root")), "no root, so nothing to write into");
    }

    /**
     * The largest thing the wire has to survive: a file whose acknowledgement carries more block indexes than
     * the container's default frame holds arrives byte for byte, and the same session still carries the next
     * transfer. This is the transfer the split edge used to drop.
     */
    @Test
    void aFileWhoseOpenAckExceedsTheContainerDefaultStillArrivesWhole(@TempDir Path agentHome) throws Exception {
        byte[] large = new byte[16 * 1024 * 1024];
        for (int i = 0; i < large.length; i++) {
            large[i] = (byte) (i * 31 + 7);
        }
        Machine machine = enrollWithFiles(agentHome);
        try (AutoCloseable daemon = machine.daemon()) {
            HttpResponse<String> pushed = push(machine, "large.bin", large, false);
            assertEquals(200, pushed.statusCode(), pushed.body());
            assertArrayEquals(
                    large,
                    Files.readAllBytes(machine.root().resolve("large.bin")),
                    "the transfer the container used to drop has to arrive whole");

            HttpResponse<String> small = push(machine, "small.bin", CONTENT, false);
            assertEquals(200, small.statusCode(), small.body());
            assertArrayEquals(
                    CONTENT,
                    Files.readAllBytes(machine.root().resolve("small.bin")),
                    "and the session that carried it is still a working session");
        }
    }

    /**
     * Raising the container's buffer moved the cliff, it did not remove it: the answer the agent owes lists
     * every block it still needs, so the block size is a ceiling on the file as well as on the frame. A push
     * past that has to be refused by the sender before a byte goes out, with the arithmetic and the knob that
     * would have made it fit, and the session has to stay usable for the next transfer.
     *
     * <p>The deployed gateway refuses a one-byte block at startup, so the geometry is driven through the
     * gateway context's own session handler: the protocol and the refusal are the real ones, only the block
     * size is the one the deployment would not accept as configuration.
     */
    @Test
    void aPushWhoseAnswerWouldNotFitOneFrameIsRefusedBeforeTheSessionIsUsed(@TempDir Path agentHome) throws Exception {
        byte[] wide = new byte[FileOpenAck.MAX_MISSING_BLOCKS + 1];
        Arrays.fill(wide, (byte) 7);
        Path source = Files.write(agentHome.resolve("wide.bin"), wide);
        Machine machine = enrollWithFiles(agentHome);
        try (AutoCloseable daemon = machine.daemon()) {
            ConfigurableApplicationContext gateway = ClusterHolder.cluster.context("access-gateway");
            AgentSessionHandler handler = gateway.getBean(AgentSessionHandler.class);
            TransferLedger ledger = gateway.getBean(TransferLedger.class);
            AgentRecord agent = gateway.getBean(AgentStore.class)
                    .findById(TenantId.STANDALONE, AgentId.parse(machine.agentId()))
                    .orElseThrow(() -> new AssertionError("the agent row is missing"));
            WebSocketFilePushGateway oneBytePerBlock = new WebSocketFilePushGateway(
                    handler, new CancelWatch(ledger), new ProgressWatch(ledger), 1, Duration.ofMinutes(10));

            FileTransferRejectedException refused = assertThrows(
                    FileTransferRejectedException.class,
                    () -> oneBytePerBlock.push(
                            agent,
                            new FilePush(
                                    UUID.randomUUID().toString(),
                                    source,
                                    "apps",
                                    "wide.bin",
                                    wide.length,
                                    OpaqueBytes.of(
                                            MessageDigest.getInstance("SHA-256").digest(wide)),
                                    false)));

            assertEquals(
                    ErrorCode.TOO_LARGE,
                    refused.code(),
                    "a geometry this wire cannot carry is a size: " + refused.getMessage());
            assertTrue(refused.getMessage().contains("45001"), refused.getMessage());
            assertTrue(
                    refused.getMessage().contains("At least 2 bytes per block"),
                    "the refusal is owed the block size that would have answered it: " + refused.getMessage());
            assertTrue(
                    refused.getMessage().contains("lightningpom.transfer.chunk-bytes"),
                    "and it names the knob this deployment has: " + refused.getMessage());
            assertFalse(Files.exists(machine.root().resolve("wide.bin")), "a refused push lands nothing");

            HttpResponse<String> after = push(machine, "after.bin", CONTENT, false);
            assertEquals(200, after.statusCode(), after.body());
            assertArrayEquals(
                    CONTENT,
                    Files.readAllBytes(machine.root().resolve("after.bin")),
                    "and the session the refusal cost nothing on still carries the next transfer");
        }
    }

    /**
     * The ledger row has to report bytes while the transfer is moving, not only once it has finished. The
     * driver writes progress through the gateway's own ledger over the shared schema, so the row in the file
     * shows the progress timestamp moved after it was opened.
     */
    @Test
    void aPushReportsItsBytesAsTheyArrive(@TempDir Path agentHome) throws Exception {
        byte[] data = new byte[2 * 1024 * 1024];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 31 + 7);
        }
        Machine machine = enrollWithFiles(agentHome);
        try (AutoCloseable daemon = machine.daemon()) {
            HttpResponse<String> pushed = push(machine, "moving.bin", data, false);
            assertEquals(200, pushed.statusCode(), pushed.body());
            assertArrayEquals(data, Files.readAllBytes(machine.root().resolve("moving.bin")));

            String transferId = JsonPath.read(pushed.body(), "$.transferId");
            long[] row = transferRow(transferId);
            assertEquals((long) data.length, row[2], "the finished row records the whole file");
            assertTrue(
                    row[1] > row[0],
                    "the driver reported progress after the row was opened: opened=" + row[0] + " progress=" + row[1]);
        }
    }

    /**
     * A push through the operator's route writes the start/finish audit pair on the asset service's own chain.
     * The pair is read back through the audit service, which never shared a context with the writer: the
     * chain has to verify and the two links have to sit next to each other.
     */
    @Test
    void aPushThroughTheUseCaseIsChainedFromStartToFinish(@TempDir Path agentHome) throws Exception {
        Machine machine = enrollWithFiles(agentHome);
        try (AutoCloseable daemon = machine.daemon()) {
            HttpResponse<String> pushed = push(machine, "deploy.txt", CONTENT, false);
            assertEquals(200, pushed.statusCode(), pushed.body());
            String transferId = JsonPath.read(pushed.body(), "$.transferId");
            assertArrayEquals(CONTENT, Files.readAllBytes(machine.root().resolve("deploy.txt")));

            List<Map<String, Object>> events = auditEventsFor(machine.console(), "file/" + transferId);
            assertEquals(2, events.size(), "one start and one finish: " + events);
            Map<String, Object> start = events.get(0);
            Map<String, Object> finish = events.get(1);
            assertEquals("file.push.start", start.get("action"));
            assertEquals("file.push.finish", finish.get("action"));
            assertEquals(
                    number(start.get("seq")) + 1, number(finish.get("seq")), "nothing was chained between the pair");
            assertEquals(start.get("hash"), finish.get("prevHash"));
            String detail = String.valueOf(finish.get("detail"));
            assertTrue(detail.contains("outcome=ok"), detail);
            assertTrue(detail.contains("sha256="), detail);
            assertTrue(detail.contains("sizeBytes=" + CONTENT.length), detail);

            HttpResponse<String> health = machine.console().get("/api/v1/audit/health");
            assertEquals(200, health.statusCode(), health.body());
            Boolean intact = JsonPath.read(health.body(), "$.intact");
            assertTrue(intact, "the chains still verify after a file crossed them: " + health.body());
        }
    }

    /**
     * A refusal by the agent has to reach the audit chain and not only the caller. The pull is answered by
     * the agent's own words over the socket, and the pair still closes with a failed finish.
     */
    @Test
    void anAgentThatRefusesThePathStillClosesItsTrail(@TempDir Path agentHome) throws Exception {
        String outside = "secret-" + UUID.randomUUID().toString().substring(0, 8) + ".txt";
        Files.write(agentHome.resolve(outside), CONTENT);
        Machine machine = enrollWithFiles(agentHome);
        try (AutoCloseable daemon = machine.daemon()) {
            HttpResponse<byte[]> refused = download(machine, "../" + outside);
            String refusal = new String(refused.body(), StandardCharsets.UTF_8);
            assertTrue(refused.statusCode() >= 400, refusal);
            assertTrue(refusal.contains(".."), refusal);

            List<Map<String, Object>> trail = auditTrail(machine.console());
            Map<String, Object> finish = trail.stream()
                    .filter(entry -> "file.pull.finish".equals(entry.get("action")))
                    .filter(entry -> String.valueOf(entry.get("detail")).contains("path=../" + outside))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no failed pull finish in the trail"));
            String target = String.valueOf(finish.get("target"));
            List<Map<String, Object>> events = trail.stream()
                    .filter(entry -> target.equals(entry.get("target")))
                    .sorted(Comparator.comparingLong(entry -> number(entry.get("seq"))))
                    .toList();
            assertEquals(2, events.size(), "a refused pull leaves a start and a finish: " + events);
            assertEquals("file.pull.start", events.get(0).get("action"));
            assertEquals("file.pull.finish", events.get(1).get("action"));
            assertEquals(
                    number(events.get(0).get("seq")) + 1, number(events.get(1).get("seq")));
            assertEquals(events.get(0).get("hash"), events.get(1).get("prevHash"));
            String detail = String.valueOf(events.get(1).get("detail"));
            assertTrue(detail.contains("outcome=failed"), detail);
            assertTrue(detail.contains("code=INVALID_REQUEST"), detail);
        }
    }

    /**
     * The spool is the receiver's own ground. A published file left behind by an earlier process has to be
     * taken back by the next pull rather than sitting there until somebody notices.
     */
    @Test
    void aPullTakesBackWhatAnInterruptedDownloadLeftBehind(@TempDir Path agentHome) throws Exception {
        Path stale =
                Files.createDirectories(ClusterHolder.gatewaySpool).resolve("leftover-from-an-earlier-process.partial");
        Files.write(stale, CONTENT);
        Files.setLastModifiedTime(stale, FileTime.from(Instant.now().minus(Duration.ofHours(6))));

        Machine machine = enrollWithFiles(agentHome);
        Files.write(machine.root().resolve("served.txt"), CONTENT);
        try (AutoCloseable daemon = machine.daemon()) {
            HttpResponse<byte[]> taken = download(machine, "served.txt");
            assertEquals(200, taken.statusCode(), new String(taken.body(), StandardCharsets.UTF_8));
            assertArrayEquals(CONTENT, taken.body());
        }
        assertFalse(Files.exists(stale), "the pull that just ran also cleared the one that never finished");
    }

    /** One machine in the cluster: its daemon, the console's edge address, the row's id, and the exposed root. */
    private record Machine(ConsoleClient console, AutoCloseable daemon, String edge, String agentId, Path root) {}

    /**
     * The ledger is shared by the two services that touch a transfer: asset-operations opens and closes the
     * row, while the gateway holding the socket moves its progress stamp. The standalone profile gives each
     * process its own memory, so this suite states the cluster's arrangement explicitly for both contexts.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class SharedTransferLedger {

        @Bean
        TransferLedger transferLedger(JdbcTemplate jdbc) {
            return new JdbcTransferLedger(jdbc);
        }
    }

    private Machine enrollWithFiles(Path agentHome) throws Exception {
        ConsoleClient console = signIn();
        String name = "web-files-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(console, name);
        Path root = Files.createDirectories(agentHome.resolve("root"));

        URI session = URI.create("ws://127.0.0.1:" + ClusterHolder.gatewayPort + SessionPaths.AGENT_SESSION);
        AgentSettings settings = new AgentSettings(
                session,
                name,
                agentHome,
                Duration.ofSeconds(20),
                false,
                "apps=" + root,
                com.lightningpom.agent.file.FileRoots.DEFAULT_MAX_FILE_BYTES,
                AgentSettings.DEFAULT_SERVICE_LOG_QUOTA_BYTES,
                secret,
                null,
                null,
                "",
                "",
                AgentSettings.EXEC_POLICY_SHADOW,
                null,
                false);
        Thread daemon =
                Thread.ofPlatform().name("contract-file-daemon").daemon().start(() -> new AgentDaemon(settings).run());

        String agentId = awaitAgentId(name);
        return new Machine(
                console,
                () -> {
                    daemon.interrupt();
                    try {
                        daemon.join(Duration.ofSeconds(10));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                },
                ClusterHolder.edge,
                agentId,
                root);
    }

    private static String mintCode(ConsoleClient client, String name) throws Exception {
        HttpResponse<String> response =
                client.post("/api/v1/enrollment-codes", "{\"agentName\":\"" + name + "\",\"ttlSeconds\":600}");
        assertEquals(201, response.statusCode(), response.body());
        return ConsoleClient.field(response.body(), "code");
    }

    /** Redeems an enrollment code for a public key without starting the daemon, for a hand-driven session. */
    private static void enrollRaw(String code, String publicKeyHex) throws Exception {
        HttpResponse<String> enrollment = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(ClusterHolder.edge + SessionPaths.AGENT_ENROLLMENT))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString("{\"code\":\"" + code
                                        + "\",\"publicKey\":\"" + publicKeyHex
                                        + "\",\"agentVersion\":\"1.0.0\"}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(201, enrollment.statusCode(), enrollment.body());
    }

    /** opened_at, progress_at, bytes_transferred, read from the shared ledger the two processes wrote. */
    private static long[] transferRow(String transferId) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + ClusterHolder.cluster.database());
                PreparedStatement query = connection.prepareStatement(
                        "SELECT opened_at_epoch_millis, progress_at_epoch_millis, bytes_transferred"
                                + " FROM file_transfer WHERE transfer_id = ?")) {
            query.setString(1, transferId);
            try (ResultSet rows = query.executeQuery()) {
                assertTrue(rows.next(), "no file_transfer row for " + transferId);
                return new long[] {rows.getLong(1), rows.getLong(2), rows.getLong(3)};
            }
        }
    }

    /** The audit service's merged view of every service's chain in the shared schema. */
    private static List<Map<String, Object>> auditTrail(ConsoleClient console) throws Exception {
        HttpResponse<String> trail = console.get("/api/v1/audit/trail?limit=500");
        assertEquals(200, trail.statusCode(), trail.body());
        return JsonPath.read(trail.body(), "$.entries");
    }

    private static List<Map<String, Object>> auditEventsFor(ConsoleClient console, String target) throws Exception {
        return auditTrail(console).stream()
                .filter(entry -> target.equals(entry.get("target")))
                .sorted(Comparator.comparingLong(entry -> number(entry.get("seq"))))
                .toList();
    }

    private static long number(Object value) {
        return ((Number) value).longValue();
    }

    /** The enrolled row's id, read from the shared file; the console needs it to name the machine. */
    private static String awaitAgentId(String name) throws Exception {
        await().atMost(Duration.ofSeconds(30))
                .alias("the machine becomes an agent")
                .until(() -> agentIdsByName(name).size() == 1);
        return agentIdsByName(name).getFirst();
    }

    private static List<String> agentIdsByName(String name) throws Exception {
        Path database = ClusterHolder.cluster.database();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                PreparedStatement query = connection.prepareStatement("SELECT id FROM agent WHERE name = ?")) {
            query.setString(1, name);
            try (ResultSet rows = query.executeQuery()) {
                List<String> found = new ArrayList<>();
                while (rows.next()) {
                    found.add(rows.getString(1));
                }
                return found;
            }
        }
    }

    private static HttpResponse<String> push(Machine machine, String path, byte[] content, boolean replace)
            throws Exception {
        ConsoleClient console = machine.console();
        HttpResponse<String> csrf = console.get("/api/v1/csrf");
        assertEquals(200, csrf.statusCode(), csrf.body());
        String header = JsonPath.read(csrf.body(), "$.headerName");
        String token = JsonPath.read(csrf.body(), "$.token");
        String boundary = "----lightningpom" + UUID.randomUUID();
        String head = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"source.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        String tail = "\r\n--" + boundary + "--\r\n";
        byte[] body = new byte[head.length() + content.length + tail.length()];
        System.arraycopy(head.getBytes(StandardCharsets.UTF_8), 0, body, 0, head.length());
        System.arraycopy(content, 0, body, head.length(), content.length);
        System.arraycopy(tail.getBytes(StandardCharsets.UTF_8), 0, body, head.length() + content.length, tail.length());

        return console.httpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(machine.edge()
                                        + "/api/v1/agents/" + machine.agentId()
                                        + "/files?rootId=apps&path=" + path + "&replace=" + replace))
                                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                                .header(header, token)
                                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<byte[]> download(Machine machine, String path) throws Exception {
        // The same cookie-handled client as the caller: a download is still an authenticated route.
        return machine.console()
                .httpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(machine.edge()
                                        + "/api/v1/agents/" + machine.agentId()
                                        + "/files/content?rootId=apps&path=" + path))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray());
    }

    private static ConsoleClient signIn() throws Exception {
        ConsoleClient client = new ConsoleClient(ClusterHolder.edge);
        assertEquals(200, client.signIn(LOGIN, PASSWORD).statusCode());
        return client;
    }

    /** The four services this suite needs; the gateway first, because its peers call it while starting. */
    static final class ClusterHolder {

        static final ServiceCluster cluster;
        static final String edge;
        static final int gatewayPort;
        static final Path gatewaySpool;

        static {
            try {
                cluster = ServiceCluster.empty();
                cluster.reserve(
                        "identity-access", "pipeline-build", "asset-operations", "audit-service", "access-gateway");
                gatewaySpool = Files.createTempDirectory("lightningpom-file-contract-spool-");
                cluster.start(
                        "access-gateway",
                        AccessGatewayApplication.class,
                        new Class<?>[] {SharedTransferLedger.class},
                        "--lightningpom.transfer.spool-directory=" + gatewaySpool.toAbsolutePath());
                cluster.start(
                        "identity-access",
                        IdentityAccessApplication.class,
                        "--lightningpom.security.bootstrap-admin-login=" + LOGIN,
                        "--lightningpom.security.bootstrap-admin-password=" + PASSWORD);
                cluster.start(
                        "asset-operations", AssetOperationsApplication.class, new Class<?>[] {SharedTransferLedger.class
                        });
                cluster.start("pipeline-build", PipelineBuildApplication.class);
                cluster.start("audit-service", AuditServiceApplication.class);
            } catch (Exception failure) {
                throw new IllegalStateException("the file contract cluster did not start", failure);
            }
            edge = cluster.baseUrl("access-gateway");
            gatewayPort = Integer.parseInt(edge.substring(edge.lastIndexOf(':') + 1));
            Runtime.getRuntime().addShutdownHook(new Thread(cluster::close, "file-contract-cluster-shutdown"));
        }
    }
}
