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
package com.lightningpom.asset.controlplane.controller;

import static com.lightningpom.asset.core.asset.AssetFileGateway.Downloaded;
import static com.lightningpom.asset.core.asset.AssetFileGateway.Entry;
import static com.lightningpom.asset.core.asset.AssetFileGateway.ExtractReport;
import static com.lightningpom.asset.core.asset.AssetFileGateway.Listing;
import static com.lightningpom.asset.core.asset.AssetFileGateway.TextFile;
import static com.lightningpom.asset.core.asset.AssetFileGateway.Written;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.ai.AiKnowledgeApplication;
import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.asset.core.asset.AssetFileGateway;
import com.lightningpom.asset.core.asset.ProbeResult;
import com.lightningpom.asset.core.asset.SshProbe;
import com.lightningpom.audit.AuditServiceApplication;
import com.lightningpom.contract.ConsoleClient;
import com.lightningpom.contract.cluster.ServiceCluster;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UpgradeStage;
import com.lightningpom.core.system.UpgradeTarget;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.identity.IdentityAccessApplication;
import com.lightningpom.observability.ObservabilityApplication;
import com.lightningpom.pipeline.PipelineBuildApplication;
import com.lightningpom.pipeline.controlplane.controller.DockerApiTest;
import com.lightningpom.pipeline.controlplane.controller.ScriptApiTest;
import com.lightningpom.pipeline.controlplane.controller.SwarmApiTest;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueItem;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildConfigStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildReleaseStepStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcBuildReleaseStore;
import com.lightningpom.pipeline.infra.jdbc.build.JdbcGitRepositoryStore;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineAdmissionStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.agent.JdbcAgentStore;
import com.lightningpom.platform.infra.jdbc.build.JdbcBuildRunStore;
import com.lightningpom.platform.infra.jdbc.identity.JdbcUserStore;
import com.lightningpom.platform.infra.jdbc.rbac.JdbcPlatformAdminStore;
import com.lightningpom.system.SystemConfigApplication;
import com.lightningpom.system.infra.jdbc.system.JdbcUpgradeJobStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The recorded surface, replayed on the real split-service cluster.
 *
 * <p>The replay layer began with single-step reads and widened to write flows.
 * Every fixture is a <em>flow</em>: {@code {flow, domain, steps:[{method, path, body?, status,
 * shape, capture?}]}}. A read is a flow of one GET step; a write flow is an ordered script that seeds state,
 * reads it back and tears it down. Each step records the status and the <em>shape</em> of its JSON body (the
 * {@code path:type} leaves), never its values: an id, a timestamp and an audit hash differ on every installation,
 * and a replay that compared them would be a fixture of one machine rather than of the contract.
 *
 * <p>After the split, one Spring context can no longer answer these routes: the console door is the access
 * gateway, the store rows are shared across eight processes, and the machine-facing stubs belong to
 * asset-operations. This harness therefore runs the packaged cluster once, seeds the shared schema through the
 * same JDBC stores the services use, substitutes the machine gateways inside asset-operations, and replays every
 * step through the edge exactly as the console would - cookie, CSRF token and all.
 */
class SurfaceReplayTest {

    private static final String ADMIN = "sre_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(SurfaceReplayTest.class);
    private static final AgentId AGENT = AgentId.parse("00000000-0000-0000-0000-000000000321");

    private static ServiceCluster cluster;
    private static String edge;
    private static JdbcTemplate jdbc;
    private static UserStore users;
    private static PlatformAdminStore platformAdmins;
    private static PipelineAdmissionStore admission;
    private static AgentStore agents;
    private static UpgradeJobStore upgradeJobs;
    private static GitRepositoryStore gitRepositories;
    private static BuildConfigStore buildConfigs;
    private static BuildRunStore buildRuns;
    private static BuildReleaseStore buildReleases;
    private static BuildReleaseStepStore buildReleaseSteps;
    private static DockerApiTest.StubGateway docker;
    private static SwarmApiTest.StubSwarmGateway swarm;
    private static FileApiTest.RecordingBrowseGateway browse;
    private static FileApiTest.RecordingPullGateway pull;
    private static ServiceApiTest.RecordingServiceGateway service;

    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeAll
    static void bootCluster() throws Exception {
        cluster = ServiceCluster.empty();
        cluster.reserve(
                "identity-access",
                "system-config",
                "asset-operations",
                "pipeline-build",
                "observability",
                "audit-service",
                "aigc",
                "access-gateway");
        // The edge must answer first: pipeline-build and asset-operations register listeners against it while
        // they are still starting, which is why every address was reserved before the first context booted.
        cluster.start("access-gateway", AccessGatewayApplication.class);
        cluster.start(
                "identity-access",
                IdentityAccessApplication.class,
                "--lightningpom.security.bootstrap-admin-login=" + ADMIN,
                "--lightningpom.security.bootstrap-admin-password=" + ADMIN_SECRET,
                "--lightningpom.login.tenants[0].tenant=33333333-3333-3333-3333-333333333333",
                "--lightningpom.login.tenants[0].display-name=Replay tenant");
        cluster.start(
                "system-config",
                SystemConfigApplication.class,
                "--lightningpom.system.certificate-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "--lightningpom.system.backup-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        cluster.start("asset-operations", AssetOperationsApplication.class, new Class<?>[] {StubAssetFiles.class});
        cluster.start(
                "pipeline-build",
                PipelineBuildApplication.class,
                "--lightningpom.pipeline.graph-editor.enabled=true",
                "--lightningpom.pipeline.poll-interval=3600000",
                "--lightningpom.pipeline.reconcile-interval=3600000",
                "--lightningpom.command-batch.scan-millis=3600000",
                "--lightningpom.alerts.eval-scan-millis=3600000");
        cluster.start("observability", ObservabilityApplication.class);
        cluster.start("audit-service", AuditServiceApplication.class);
        cluster.start("aigc", AiKnowledgeApplication.class);
        edge = cluster.baseUrl("access-gateway");

        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:sqlite:" + cluster.database().toAbsolutePath());
        jdbc = new JdbcTemplate(dataSource);
        TransactionTemplate transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        users = new JdbcUserStore(jdbc);
        platformAdmins = new JdbcPlatformAdminStore(jdbc);
        agents = new JdbcAgentStore(jdbc);
        upgradeJobs = new JdbcUpgradeJobStore(jdbc);
        admission = new JdbcPipelineAdmissionStore(jdbc, DatabaseVendor.SQLITE);
        gitRepositories = new JdbcGitRepositoryStore(jdbc);
        buildConfigs = new JdbcBuildConfigStore(jdbc);
        buildRuns = new JdbcBuildRunStore(jdbc);
        buildReleases = new JdbcBuildReleaseStore(jdbc, transactions);
        buildReleaseSteps = new JdbcBuildReleaseStepStore(jdbc);

        var assetContext = cluster.context("asset-operations");
        docker = assetContext.getBean(DockerApiTest.StubGateway.class);
        swarm = assetContext.getBean(SwarmApiTest.StubSwarmGateway.class);
        browse = assetContext.getBean(FileApiTest.RecordingBrowseGateway.class);
        pull = assetContext.getBean(FileApiTest.RecordingPullGateway.class);
        service = assetContext.getBean(ServiceApiTest.RecordingServiceGateway.class);

        // Seeding through the JDBC stores bypasses the services' own routes, so the audit chain that the
        // recorded ops flows read has to be appended explicitly to the shared schema.
        new com.lightningpom.platform.infra.jdbc.audit.JdbcAuditRecorder(
                        jdbc, DatabaseVendor.SQLITE, "lightningpom-audit-service")
                .append(com.lightningpom.core.audit.AuditEvent.of(
                        TenantId.STANDALONE, "replay", "system.backup.create", "system", "replay seed", Instant.now()));

        grantPlatformAdmin();
        seedPipelineAdminDomain();
        seedTheAgentDomain();
        seedTheUpgradeDomain();
        seedTheBuildDomain();
    }

    @AfterAll
    static void stopCluster() {
        if (cluster != null) {
            cluster.close();
        }
    }

    /** The platform routes need a platform administrator; the bootstrap account is granted one here. */
    private static void grantPlatformAdmin() {
        UserAccount admin = users.findByLogin(ADMIN).orElseThrow();
        if (!platformAdmins.exists(admin.id())) {
            platformAdmins.grant(admin.id(), "replay", Instant.now());
        }
    }

    private static void seedPipelineAdminDomain() {
        Instant now = Instant.now();
        UUID runId = UUID.randomUUID();
        admission.createQueueItem(new PipelineQueueItem(
                UUID.randomUUID(),
                TenantId.STANDALONE.value(),
                PipelineQueueItem.SubjectType.RUN,
                runId,
                runId,
                null,
                "definition:replay",
                5,
                PipelineQueueItem.State.WAITING,
                now,
                now.plusSeconds(3600),
                null,
                null,
                now,
                now));
    }

    /**
     * The agent and command domains read through gateways and stores the standalone reads never touch. One
     * enrolled machine plus representative gateway answers let every flow resolve {{agentId}} from the fleet
     * list and read a shape without a live SSH host or Docker daemon. The browse entries carry the current
     * epoch millis so the metric-history window can be captured from them and stay inside its seven-day bound on
     * any later replay rather than ageing out of a fixture written once.
     */
    private static void seedTheAgentDomain() {
        Instant now = Instant.now();
        if (agents.findById(TenantId.STANDALONE, AGENT).isEmpty()) {
            agents.save(new AgentRecord(
                    AGENT, TenantId.STANDALONE, "replay-box", "00".repeat(32), "1.0.0", now, now, null));
        }
        docker.reset();
        // Over a real HTTP connector an emitter that never closes would hang the step; MockMvc did not wait.
        docker.logCloseReason = com.lightningpom.protocol.DockerLogCloseReason.COMPLETED;
        docker.containers = List.of(new com.lightningpom.protocol.DockerContainersResult.Container(
                "c1", "web", "nginx:1.27", "running", "Up"));
        docker.images =
                List.of(new com.lightningpom.protocol.DockerImagesResult.Image("i1", List.of("nginx:1.27"), 10L, 20L));
        docker.networks =
                List.of(new com.lightningpom.protocol.DockerNetworksResult.Network("n1", "bridge", "bridge", "local"));
        docker.volumes = List.of(new com.lightningpom.protocol.DockerVolumesResult.Volume(
                "data", "local", "/var/lib/docker/volumes/data"));
        swarm.reset();
        swarm.logCloseReason = docker.logCloseReason;
        swarm.nodes = List.of(new com.lightningpom.protocol.SwarmNodesResult.Node(
                "n1", "node-1", "127.0.0.1:2377", "ready", "manager", "active"));
        swarm.services = List.of(new com.lightningpom.protocol.SwarmServicesResult.Service(
                "svc1", "web", "nginx:1.27", "replicated", 1));
        swarm.tasks = List.of(
                new com.lightningpom.protocol.SwarmTasksResult.Task("t1", "web.1", "svc1", "n1", "running", "running"));
        browse.entries = List.of(
                new com.lightningpom.protocol.FileEntry("hello.txt", "hello.txt", false, 5, now.toEpochMilli()),
                new com.lightningpom.protocol.FileEntry(
                        "world.txt", "world.txt", false, 5, now.toEpochMilli() + 60_000));
        browse.text = new FileBrowseGateway.Text("hello", 5, false, false);
        pull.content = "replay content".getBytes(UTF_8);
        service.definitions.clear();
        service.actions.clear();
        service.offline = false;
        service.refuse = false;
        service.tailText = "replay log line";
        service.tailLineCount = 1;
        service.tailTruncated = false;
    }

    /** The upgrade domain reads a job row, so one is seeded: the progress card and the per-job route need one. */
    private static void seedTheUpgradeDomain() {
        if (upgradeJobs.list("PLATFORM", null, 20).isEmpty()) {
            Instant now = Instant.now();
            upgradeJobs.record(new UpgradeJobStore.UpgradeJob(
                    UUID.randomUUID(),
                    UpgradeTarget.PLATFORM,
                    null,
                    null,
                    "1.0.0",
                    "1.1.0",
                    UpgradeStage.PENDING,
                    0,
                    "",
                    "lightningpom-system-config-1.1.0.tar.gz",
                    "a".repeat(64),
                    "replay",
                    now,
                    now));
        }
    }

    /** The build read face reads store rows, not a live runner. */
    private static void seedTheBuildDomain() {
        Instant now = Instant.now();
        UUID repoId = UUID.randomUUID();
        UUID configId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID batchId = UUID.randomUUID();
        gitRepositories.create(new GitRepository(
                repoId,
                TenantId.STANDALONE,
                "https://git.example.com/replay/widget.git",
                "ops",
                new com.lightningpom.core.asset.SealedSecret("sealed", 1),
                "replay",
                now));
        buildConfigs.create(new BuildConfig(
                configId,
                TenantId.STANDALONE,
                "replay-config",
                repoId,
                "main",
                "mvn -B package",
                List.of("target/app.jar"),
                14,
                now,
                "replay",
                now,
                "replay"));
        buildRuns.createQueued(TenantId.STANDALONE, runId, configId, AGENT, "replay", now);
        buildRuns.markRunning(TenantId.STANDALONE, runId, now);
        buildRuns.finish(
                TenantId.STANDALONE,
                runId,
                BuildRunStatus.SUCCEEDED,
                0,
                null,
                "0123456789abcdef0123456789abcdef01234567",
                false,
                now);
        BuildRelease target = new BuildRelease(
                UUID.randomUUID(),
                batchId,
                TenantId.STANDALONE,
                configId,
                runId,
                BuildReleaseStatus.RUNNING,
                AGENT,
                "files",
                "apps/widget",
                false,
                null,
                null,
                "replay",
                now,
                null,
                null,
                0,
                0,
                null,
                null);
        BuildReleaseBatch batch = new BuildReleaseBatch(
                batchId,
                TenantId.STANDALONE,
                configId,
                runId,
                BuildReleaseBatchStatus.RUNNING,
                1,
                0,
                0,
                null,
                null,
                "replay",
                now,
                null,
                0,
                0,
                null,
                null);
        buildReleases.createRunning(batch, List.of(target));
        buildReleaseSteps.append(
                TenantId.STANDALONE,
                batchId,
                null,
                BuildReleaseStepKind.PULL,
                BuildReleaseStepStatus.SUCCEEDED,
                "manifest.txt (9 bytes)",
                now);
    }

    @Test
    void everyRecordedFlowStillAnswersItsShape() throws Exception {
        Path directory = Path.of(System.getProperty("user.dir")).resolve("src/test/resources/replay");
        boolean hasFixtures;
        try (Stream<Path> list = Files.isDirectory(directory) ? Files.list(directory) : Stream.empty()) {
            hasFixtures = list.anyMatch(path -> path.toString().endsWith(".json"));
        }
        if (!hasFixtures) {
            recordReads(directory);
            throw new AssertionError("no replay fixtures in " + directory + " - recorded the standalone reads from"
                    + " this tree; commit the files under src/test/resources/replay/ and re-run");
        }
        replay(directory);
    }

    private void replay(Path directory) throws Exception {
        List<Path> files;
        try (Stream<Path> list = Files.list(directory)) {
            files = list.filter(path -> path.toString().endsWith(".json"))
                    .sorted()
                    .toList();
        }
        // Standalone reads replay first, on the pristine installation, so a write flow's seeded state
        // (a named tenant, an extra member) cannot widen a read's recorded shape.
        List<Path> fixtures = new ArrayList<>();
        List<Path> writeFlows = new ArrayList<>();
        for (Path path : files) {
            JsonNode steps = mapper.readTree(Files.readString(path, UTF_8)).get("steps");
            boolean read = steps.size() == 1
                    && steps.get(0).get("method").asString().equals("GET")
                    && !steps.get(0).has("capture");
            (read ? fixtures : writeFlows).add(path);
        }
        fixtures.addAll(writeFlows);
        List<String> differences = new ArrayList<>();
        Map<Path, ObjectNode> recorded = new LinkedHashMap<>();
        for (Path fixture : fixtures) {
            ObjectNode flow = (ObjectNode) mapper.readTree(Files.readString(fixture, UTF_8));
            String flowName = flow.get("flow").asString();
            ConsoleClient client = signIn();
            Map<String, String> captured = new LinkedHashMap<>();
            boolean flowRecorded = false;
            for (JsonNode stepNode : flow.get("steps")) {
                ObjectNode step = (ObjectNode) stepNode;
                String method = step.get("method").asString();
                String path = substitute(step.get("path").asString(), captured);
                String label = flowName + " " + method + " " + path;
                if (path.contains("{{")) {
                    differences.add(label + ": unresolved capture in path");
                    continue;
                }
                String content = null;
                if (step.has("body")) {
                    content = substitute(step.get("body").toString(), captured);
                    if (content.contains("{{")) {
                        differences.add(label + ": unresolved capture in body");
                        continue;
                    }
                }
                LOG.info("replaying {}", label);
                HttpResponse<String> result =
                        method.equals("GET") ? client.get(path) : client.write(method, path, content);
                int answered = result.statusCode();
                String body = result.body();
                if (answered != step.get("status").asInt()) {
                    String snippet = body.length() > 200 ? body.substring(0, 200) : body;
                    differences.add(label + ": status " + answered + " but the fixture says "
                            + step.get("status").asInt() + " body=" + snippet);
                    continue;
                }
                String contentType = result.headers().firstValue("Content-Type").orElse("");
                boolean jsonBody = contentType.contains("json");
                if (jsonBody && !body.isBlank()) {
                    Set<String> answeredShape = shape(mapper.readTree(body));
                    if (step.has("shape")) {
                        Set<String> expected = new TreeSet<>();
                        for (JsonNode node : step.get("shape")) {
                            expected.add(node.asString());
                        }
                        if (!answeredShape.equals(expected)) {
                            Set<String> added = new TreeSet<>(answeredShape);
                            added.removeAll(expected);
                            Set<String> removed = new TreeSet<>(expected);
                            removed.removeAll(answeredShape);
                            differences.add(label + ": added=" + added + " removed=" + removed);
                        }
                    } else {
                        ArrayNode shapeNode = step.putArray("shape");
                        answeredShape.forEach(shapeNode::add);
                        flowRecorded = true;
                    }
                }
                if (step.has("capture") && jsonBody && !body.isBlank()) {
                    ObjectNode capture = (ObjectNode) step.get("capture");
                    for (var entry : capture.properties()) {
                        Object value = JsonPath.read(body, entry.getValue().asString());
                        captured.put(entry.getKey(), String.valueOf(value));
                    }
                }
            }
            if (flowRecorded) {
                recorded.put(fixture, flow);
            }
        }
        if (!recorded.isEmpty()) {
            for (var entry : recorded.entrySet()) {
                Files.writeString(
                        entry.getKey(),
                        mapper.writerWithDefaultPrettyPrinter().writeValueAsString(entry.getValue()),
                        UTF_8);
            }
            throw new AssertionError("recorded " + recorded.size() + " flow fixture shape(s) from this tree; commit"
                    + " the files under src/test/resources/replay/ and re-run"
                    + (differences.isEmpty() ? "" : ". Also fix these differences: " + differences));
        }
        Assertions.assertTrue(differences.isEmpty(), "the recorded surface's shape moved: " + differences);
    }

    private void recordReads(Path directory) throws Exception {
        Files.createDirectories(directory);
        ConsoleClient client = signIn();
        for (String path : List.of(
                "/api/v1/csrf",
                "/api/v1/session",
                "/api/v1/tenants",
                "/api/v1/me/permissions",
                "/api/v1/ops/summary",
                "/api/v1/ops/watch")) {
            HttpResponse<String> result = client.get(path);
            ObjectNode flow = mapper.createObjectNode();
            flow.put("flow", "read-" + slug(path));
            flow.put("domain", path.startsWith("/api/v1/ops") ? "ops" : "identity");
            ObjectNode step = flow.putArray("steps").addObject();
            step.put("method", "GET");
            step.put("path", path);
            step.put("status", result.statusCode());
            ArrayNode shapeNode = step.putArray("shape");
            String body = result.body();
            if (!body.isBlank()) {
                shape(mapper.readTree(body)).forEach(shapeNode::add);
            }
            Files.writeString(
                    directory.resolve(slug(path) + ".json"),
                    mapper.writerWithDefaultPrettyPrinter().writeValueAsString(flow),
                    UTF_8);
        }
    }

    private static ConsoleClient signIn() throws Exception {
        ConsoleClient client = new ConsoleClient(edge);
        HttpResponse<String> login = client.signIn(ADMIN, ADMIN_SECRET);
        Assertions.assertEquals(200, login.statusCode(), "sign-in at the edge failed: " + login.body());
        return client;
    }

    private static String substitute(String template, Map<String, String> captured) {
        String out = template;
        for (var entry : captured.entrySet()) {
            out = out.replace("{{" + entry.getKey() + "}}", entry.getValue());
        }
        return out;
    }

    private static String domainOf(String path) {
        return path.startsWith("/api/v1/ops") ? "ops" : "identity";
    }

    private static String slug(String path) {
        return path.substring("/api/v1/".length()).replace('/', '_');
    }

    /** Every leaf of the body as {@code path:type}, with arrays collapsed to {@code path:array}. */
    private static Set<String> shape(JsonNode body) {
        Set<String> out = new TreeSet<>();
        walk(body, "$", out);
        return out;
    }

    private static void walk(JsonNode node, String path, Set<String> out) {
        if (node.isObject()) {
            for (var entry : node.properties()) {
                walk(entry.getValue(), path + "." + entry.getKey(), out);
            }
        } else if (node.isArray()) {
            out.add(path + ":array");
            for (JsonNode item : node) {
                walk(item, path + "[]", out);
            }
        } else {
            out.add(path + ":" + type(node));
        }
    }

    private static String type(JsonNode node) {
        if (node.isString()) {
            return "string";
        }
        if (node.isNumber()) {
            return "number";
        }
        if (node.isBoolean()) {
            return "boolean";
        }
        return "null";
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class StubAssetFiles {

        private static final Instant MTIME = Instant.parse("2026-01-01T00:00:00Z");
        private static final String CONTENT = "replay content";

        @Bean
        @Primary
        AssetFileGateway stubAssetFileGateway() {
            return new AssetFileGateway() {
                @Override
                public Listing list(Asset asset, AssetCredentials credentials, String path) {
                    return new Listing(
                            path,
                            null,
                            List.of(new Entry(
                                    "replay.txt",
                                    "FILE",
                                    CONTENT.length(),
                                    MTIME,
                                    "0644",
                                    "replay",
                                    "replay",
                                    null,
                                    true)));
                }

                @Override
                public TextFile readText(Asset asset, AssetCredentials credentials, String path) {
                    return new TextFile(
                            path, CONTENT, sha256(CONTENT), CONTENT.length(), "0644", MTIME, "replay", "replay");
                }

                @Override
                public Downloaded download(Asset asset, AssetCredentials credentials, String path, Path destination) {
                    try {
                        Files.writeString(destination, CONTENT);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                    return new Downloaded(CONTENT.length(), sha256(CONTENT));
                }

                @Override
                public Written writeText(Asset a, AssetCredentials c, String p, String content, String expectedSha256) {
                    throw new UnsupportedOperationException("the replay stub only reads");
                }

                @Override
                public Written upload(Asset a, AssetCredentials c, String p, Path source, boolean replace) {
                    throw new UnsupportedOperationException("the replay stub only reads");
                }

                @Override
                public void mkdir(Asset a, AssetCredentials c, String p) {
                    throw new UnsupportedOperationException("the replay stub only reads");
                }

                @Override
                public void rename(Asset a, AssetCredentials c, String p, String newName) {
                    throw new UnsupportedOperationException("the replay stub only reads");
                }

                @Override
                public void chmod(Asset a, AssetCredentials c, String p, int mode) {
                    throw new UnsupportedOperationException("the replay stub only reads");
                }

                @Override
                public void delete(Asset a, AssetCredentials c, String p, boolean recursive) {
                    throw new UnsupportedOperationException("the replay stub only reads");
                }

                @Override
                public ExtractReport extract(
                        Asset a, AssetCredentials c, String archivePath, String targetPath, boolean replace) {
                    throw new UnsupportedOperationException("the replay stub only reads");
                }

                @Override
                public Written compress(
                        Asset a, AssetCredentials c, List<String> paths, String targetPath, boolean replace) {
                    throw new UnsupportedOperationException("the replay stub only reads");
                }
            };
        }

        @Bean
        @Primary
        SshProbe stubSshProbe() {
            return (asset, credentials) -> new ProbeResult("SHA-256:cmVwbGF5LWhvc3Qta2V5LWZpbmdlcnByaW50");
        }

        /** The Docker, Swarm, file-browse, file-pull and command ports the agent and command flows read through. */
        @Bean
        @Primary
        DockerApiTest.StubGateway stubDockerGateway() {
            return new DockerApiTest.StubGateway();
        }

        @Bean
        @Primary
        SwarmApiTest.StubSwarmGateway stubSwarmGateway() {
            return new SwarmApiTest.StubSwarmGateway();
        }

        @Bean
        @Primary
        FileApiTest.RecordingBrowseGateway stubBrowseGateway() {
            return new FileApiTest.RecordingBrowseGateway();
        }

        @Bean
        @Primary
        FileApiTest.RecordingPullGateway stubPullGateway() {
            return new FileApiTest.RecordingPullGateway();
        }

        @Bean
        @Primary
        ScriptApiTest.RecordingGateway stubCommandGateway() {
            return new ScriptApiTest.RecordingGateway();
        }

        @Bean
        @Primary
        ServiceApiTest.RecordingServiceGateway stubServiceGateway() {
            return new ServiceApiTest.RecordingServiceGateway();
        }

        /**
         * Runs a dispatch on the calling thread so a run is terminal by the time its 202 answers. The production
         * worker is a virtual thread, and a replay that polled a run mid-flight would record {@code exitCode:null}
         * on one installation and {@code exitCode:number} on the next - a fixture of the race, not of the contract.
         */
        @Bean
        @Primary
        CommandRunExecutor stubCommandRunExecutor() {
            return Runnable::run;
        }

        private static String sha256(String text) {
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                return HexFormat.of().formatHex(digest.digest(text.getBytes(UTF_8)));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
