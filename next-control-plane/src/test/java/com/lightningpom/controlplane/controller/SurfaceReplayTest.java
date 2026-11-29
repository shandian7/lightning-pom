package com.lightningpom.controlplane.controller;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetFileGateway;
import com.lightningpom.core.asset.AssetFileGateway.Downloaded;
import com.lightningpom.core.asset.AssetFileGateway.Entry;
import com.lightningpom.core.asset.AssetFileGateway.ExtractReport;
import com.lightningpom.core.asset.AssetFileGateway.Listing;
import com.lightningpom.core.asset.AssetFileGateway.TextFile;
import com.lightningpom.core.asset.AssetFileGateway.Written;
import com.lightningpom.core.asset.ProbeResult;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.asset.SshProbe;
import com.lightningpom.core.build.BuildConfig;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.BuildRelease;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.core.build.BuildReleaseStepStore;
import com.lightningpom.core.build.BuildReleaseStore;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.core.pipeline.PipelineQueueItem;
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UpgradeStage;
import com.lightningpom.core.system.UpgradeTarget;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerVolumesResult;
import com.lightningpom.protocol.FileEntry;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import java.io.IOException;
import java.io.UncheckedIOException;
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
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The recorded surface, replayed on a fresh installation.
 *
 * <p>{@code T319} (M16-8) opened the replay layer with single-step reads; {@code T320} (M16-9) widened it to
 * write flows. Every fixture is now a <em>flow</em>: {@code {flow, domain, steps:[{method, path, body?, status,
 * shape, capture?}]}}. A read is a flow of one GET step; a write flow is an ordered script that seeds state,
 * reads it back and tears it down. Each step records the status and the <em>shape</em> of its JSON body (the
 * {@code path:type} leaves), never its values: an id, a timestamp and an audit hash differ on every installation,
 * and a replay that compared them would be a fixture of one machine rather than of the contract. The request
 * body, by contrast, records fixed seed values - those are inputs the test controls, not machine-specific
 * outputs - so the script is executable as written.
 *
 * <p>Steps share a session and a capture map: a step's {@code capture} names JSON paths into its response
 * ({@code {"agentId":"$.id"}}) and later steps reference them as {@code {{agentId}}} in their path or body.
 * Named captures, not positional indices, so inserting a step does not break a reference.
 *
 * <p>The first run in a checkout without fixtures records the standalone reads and fails, so they are committed
 * deliberately rather than appearing on a later green run. Write flows are authored, not auto-recorded. The rest
 * of the read surface is registered as pending in {@code next-archtests/replay-routes.tsv}, one reason per domain.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret",
            "lightningpom.login.tenants[0].tenant=33333333-3333-3333-3333-333333333333",
            "lightningpom.login.tenants[0].display-name=Replay tenant",
            "lightningpom.command-batch.scan-millis=3600000",
            "lightningpom.alerts.eval-scan-millis=3600000",
            // The pipeline executor would otherwise create the first stage run while the flow is reading the
            // stage list, and the recorded shape would be a coin toss between an empty list and one stage.
            "lightningpom.pipeline.poll-interval=3600000",
            "lightningpom.pipeline.reconcile-interval=3600000",
            // The flow records the simulate route, which is gated on the editor capability rather than on a DTO bit.
            "lightningpom.pipeline.graph-editor.enabled=true",
            "lightningpom.system.certificate-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "lightningpom.system.backup-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
class SurfaceReplayTest {

    private static final String ADMIN = "sre_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";

    /** The one machine the agent and command flows read; fixed so a capture from the fleet list resolves to it. */
    private static final AgentId AGENT = AgentId.parse("00000000-0000-0000-0000-000000000321");

    private static final String DATABASE = "target/surface-replay-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    /** The standalone reads recorded on a fresh install; write flows are authored deliberately. */
    private static final List<String> RECORDED_READS = List.of(
            "/api/v1/csrf",
            "/api/v1/session",
            "/api/v1/tenants",
            "/api/v1/me/permissions",
            "/api/v1/ops/summary",
            "/api/v1/ops/watch");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private UserStore users;

    @Autowired
    private PlatformAdminStore platformAdmins;

    @Autowired
    private PipelineAdmissionStore admission;

    @Autowired
    private AgentStore agents;

    @Autowired
    private UpgradeJobStore upgradeJobs;

    @Autowired
    private DockerApiTest.StubGateway docker;

    @Autowired
    private SwarmApiTest.StubSwarmGateway swarm;

    @Autowired
    private FileApiTest.RecordingBrowseGateway browse;

    @Autowired
    private FileApiTest.RecordingPullGateway pull;

    @Autowired
    private ServiceApiTest.RecordingServiceGateway service;

    @Autowired
    private GitRepositoryStore gitRepositories;

    @Autowired
    private BuildConfigStore buildConfigs;

    @Autowired
    private BuildRunStore buildRuns;

    @Autowired
    private BuildReleaseStore buildReleases;

    @Autowired
    private BuildReleaseStepStore buildReleaseSteps;

    private final ObjectMapper mapper = new ObjectMapper();

    /** The platform routes need a platform administrator; the bootstrap account is granted one here. */
    @BeforeEach
    void grantPlatformAdmin() {
        UserAccount admin = users.findByLogin(ADMIN).orElseThrow();
        if (!platformAdmins.exists(admin.id())) {
            platformAdmins.grant(admin.id(), "replay", Instant.now());
        }
    }

    @BeforeEach
    void seedPipelineAdminDomain() {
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
     * enrolled machine plus representative gateway answers let every flow resolve {@code {{agentId}}} from the
     * fleet list and read a shape without a live SSH host or Docker daemon. The browse entries carry the current
     * epoch millis so the metric-history window can be captured from them and stay inside its seven-day bound on
     * any later replay rather than ageing out of a fixture written once.
     */
    @BeforeEach
    void seedTheAgentDomain() {
        Instant now = Instant.now();
        if (agents.findById(TenantId.STANDALONE, AGENT).isEmpty()) {
            agents.save(new AgentRecord(
                    AGENT, TenantId.STANDALONE, "replay-box", "00".repeat(32), "1.0.0", now, now, null));
        }
        docker.reset();
        docker.containers = List.of(new DockerContainersResult.Container("c1", "web", "nginx:1.27", "running", "Up"));
        docker.images = List.of(new DockerImagesResult.Image("i1", List.of("nginx:1.27"), 10L, 20L));
        docker.networks = List.of(new DockerNetworksResult.Network("n1", "bridge", "bridge", "local"));
        docker.volumes = List.of(new DockerVolumesResult.Volume("data", "local", "/var/lib/docker/volumes/data"));
        swarm.reset();
        swarm.nodes =
                List.of(new SwarmNodesResult.Node("n1", "node-1", "127.0.0.1:2377", "ready", "manager", "active"));
        swarm.services = List.of(new SwarmServicesResult.Service("svc1", "web", "nginx:1.27", "replicated", 1));
        swarm.tasks = List.of(new SwarmTasksResult.Task("t1", "web.1", "svc1", "n1", "running", "running"));
        browse.entries = List.of(
                new FileEntry("hello.txt", "hello.txt", false, 5, now.toEpochMilli()),
                new FileEntry("world.txt", "world.txt", false, 5, now.toEpochMilli() + 60_000));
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

    /**
     * The upgrade domain reads a job row, so one is seeded: the progress card and the per-job route have nothing
     * to answer without one, and a replay that captured an id from an empty list would be a fixture of a
     * machine that had just run an upgrade.
     */
    @BeforeEach
    void seedTheUpgradeDomain() {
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
                    "lightningpom-control-plane-1.1.0.tar.gz",
                    "a".repeat(64),
                    "replay",
                    now,
                    now));
        }
    }

    /**
     * The build read face reads store rows, not a live runner: a repository, a configuration, one succeeded run
     * and one running release batch with a shared pull step. Seeding the chain directly avoids the runner-session
     * gate a POST run would hit and the background dispatch a POST release would race against the shape read.
     */
    @BeforeEach
    void seedTheBuildDomain() {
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
                new SealedSecret("sealed", 1),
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
                    && steps.get(0).get("method").asText().equals("GET")
                    && !steps.get(0).has("capture");
            (read ? fixtures : writeFlows).add(path);
        }
        fixtures.addAll(writeFlows);
        List<String> differences = new ArrayList<>();
        Map<Path, ObjectNode> recorded = new LinkedHashMap<>();
        for (Path fixture : fixtures) {
            ObjectNode flow = (ObjectNode) mapper.readTree(Files.readString(fixture, UTF_8));
            String flowName = flow.get("flow").asText();
            MockHttpSession session = signIn();
            Map<String, String> captured = new LinkedHashMap<>();
            boolean flowRecorded = false;
            for (JsonNode stepNode : flow.get("steps")) {
                ObjectNode step = (ObjectNode) stepNode;
                String method = step.get("method").asText();
                String path = substitute(step.get("path").asText(), captured);
                String label = flowName + " " + method + " " + path;
                if (path.contains("{{")) {
                    differences.add(label + ": unresolved capture in path");
                    continue;
                }
                MockHttpServletRequestBuilder request = request(method, path).session(session);
                if (!method.equals("GET")) {
                    request.with(csrf());
                }
                if (step.has("body")) {
                    String body = substitute(step.get("body").toString(), captured);
                    if (body.contains("{{")) {
                        differences.add(label + ": unresolved capture in body");
                        continue;
                    }
                    request.contentType(MediaType.APPLICATION_JSON).content(body);
                }
                MvcResult result = mvc.perform(request).andReturn();
                int answered = result.getResponse().getStatus();
                String body = result.getResponse().getContentAsString();
                if (answered != step.get("status").asInt()) {
                    String snippet = body.length() > 200 ? body.substring(0, 200) : body;
                    differences.add(label + ": status " + answered + " but the fixture says "
                            + step.get("status").asInt() + " body=" + snippet);
                    continue;
                }
                String contentType = result.getResponse().getContentType();
                boolean jsonBody = contentType != null && contentType.contains("json");
                if (jsonBody && !body.isBlank()) {
                    Set<String> answeredShape = shape(mapper.readTree(body));
                    if (step.has("shape")) {
                        Set<String> expected = new TreeSet<>();
                        for (JsonNode node : step.get("shape")) {
                            expected.add(node.asText());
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
                        Object value = JsonPath.read(body, entry.getValue().asText());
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
        MockHttpSession session = signIn();
        for (String path : RECORDED_READS) {
            MvcResult result = mvc.perform(get(path).session(session)).andReturn();
            ObjectNode flow = mapper.createObjectNode();
            flow.put("flow", "read-" + slug(path));
            flow.put("domain", domainOf(path));
            ObjectNode step = flow.putArray("steps").addObject();
            step.put("method", "GET");
            step.put("path", path);
            step.put("status", result.getResponse().getStatus());
            ArrayNode shapeNode = step.putArray("shape");
            String body = result.getResponse().getContentAsString();
            if (!body.isBlank()) {
                shape(mapper.readTree(body)).forEach(shapeNode::add);
            }
            Files.writeString(
                    directory.resolve(slug(path) + ".json"),
                    mapper.writerWithDefaultPrettyPrinter().writeValueAsString(flow),
                    UTF_8);
        }
    }

    private static MockHttpServletRequestBuilder request(String method, String path) {
        return switch (method) {
            case "GET" -> get(path);
            case "POST" -> post(path);
            case "PUT" -> put(path);
            case "DELETE" -> delete(path);
            default -> throw new IllegalArgumentException("unsupported replay method " + method);
        };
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

    private MockHttpSession signIn() throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + ADMIN + "\",\"password\":\"" + ADMIN_SECRET + "\"}"))
                .andExpect(status().isOk());
        return session;
    }

    /** A fake SFTP filesystem so the asset file reads answer a shape without a live SSH host. */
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
