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
package com.lightningpom.pipeline.controlplane.controller;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildHookSignature;
import com.lightningpom.pipeline.core.pipeline.PipelineApproval;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResult;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import com.lightningpom.protocol.OpaqueBytes;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The pipeline door over real HTTP, with the three facts the acceptance list names and a fake store cannot
 * prove: an OBSERVER sees the list but no detail, log or artifact surface answers them anything but 403, and a
 * caller standing in another tenant gets 404 rather than a hint that the row exists.
 *
 * <p>The executor is parked for the length of this class ({@code poll-interval=1h}): a queued run is the
 * fixture, not something to advance, and letting the scheduler claim it would race every assertion about a
 * run that is supposed to stay where the trigger left it.
 *
 * <p>The other cases pin the refusals the API document promises - a duplicate name, a deleted name that stays
 * reserved, a disabled definition that will not start, a lost optimistic race - against the actual status
 * codes rather than against the exception types, which is the only layer where {@code @Order} on the advice
 * and the error envelope are part of the answer.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=pipeline_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret",
            "lightningpom.pipeline.poll-interval=1h",
            "lightningpom.pipeline.orchestration.enabled=true",
            "lightningpom.pipeline.dag.enabled=true",
            "lightningpom.pipeline.conditions.enabled=true",
            "lightningpom.pipeline.joins.enabled=true",
            "lightningpom.pipeline.matrix.enabled=true",
            "lightningpom.pipeline.loops.enabled=true",
            "lightningpom.pipeline.chains.enabled=true",
            "lightningpom.pipeline.graph-editor.enabled=true"
        })
class PipelineApiTest {

    private static final String DATABASE = "target/pipeline-api-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "pipeline_admin";
    private static final java.util.UUID ADMIN_ID = java.util.UUID.randomUUID();
    private static final java.util.UUID VIEWER_ID = java.util.UUID.randomUUID();
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final String OPERATOR = "pipeline_operator";
    private static final String OPERATOR_SECRET = "operator-secret-long";
    private static final String OBSERVER = "pipeline_observer";
    private static final String OBSERVER_SECRET = "observer-secret-long";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private TenantStore tenants;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @Autowired
    private GitRepositoryStore repositories;

    @Autowired
    private BuildConfigStore builds;

    @Autowired
    private PipelineStore pipelines;

    @Autowired
    private com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore approvals;

    @Autowired
    private AgentStore agents;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private FilePullGateway pulls;

    // One repository and one build configuration for the class: the seed is idempotent by url and name, and a
    // fresh pair per test would leave the shared SQLite file with configurations no assertion names.
    private static final UUID repositoryId = UUID.randomUUID();
    private static final UUID buildConfigId = UUID.randomUUID();

    @BeforeEach
    void seedAccountsRepositoryAndBuild() {
        Instant now = Instant.now();
        PipelineTestRbac.seedBuiltinRoles(jdbc, TenantId.STANDALONE, now);
        // The store refuses a write that would leave the tenant with no active full-role member. This class
        // signs its owner through the boundary helper rather than a real login, so the account it stands in
        // for has to exist - and it has to be seeded before the first non-owner account, or that insert is
        // itself the write the guard refuses.
        if (users.findByLogin(ADMIN).isEmpty()) {
            users.save(
                    UserAccount.local(ADMIN_ID, ADMIN, "Pipeline Admin", hasher.hash(ADMIN_SECRET.toCharArray()), now),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    now);
        }
        if (users.findByLogin(OPERATOR).isEmpty()) {
            users.save(
                    UserAccount.local(
                            PipelineBoundaryAuth.idFor(OPERATOR),
                            OPERATOR,
                            "Pipeline Operator",
                            hasher.hash(OPERATOR_SECRET.toCharArray()),
                            now),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR),
                    now);
        }
        if (users.findByLogin(OBSERVER).isEmpty()) {
            users.save(
                    UserAccount.local(
                            PipelineBoundaryAuth.idFor(OBSERVER),
                            OBSERVER,
                            "Pipeline Observer",
                            hasher.hash(OBSERVER_SECRET.toCharArray()),
                            now),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    now);
        }
        if (repositories
                .findByUrl(TenantId.STANDALONE, "https://git.example.com/acme/pipeline.git")
                .isEmpty()) {
            repositories.create(new GitRepository(
                    repositoryId,
                    TenantId.STANDALONE,
                    "https://git.example.com/acme/pipeline.git",
                    "ops",
                    new SealedSecret("sealed", 1),
                    ADMIN,
                    now));
        }
        if (builds.find(TenantId.STANDALONE, buildConfigId).isEmpty()) {
            builds.create(new BuildConfig(
                    buildConfigId,
                    TenantId.STANDALONE,
                    "pipeline-app",
                    repositoryId,
                    "main",
                    "mvn -B package",
                    List.of("target/app.jar"),
                    14,
                    now,
                    ADMIN,
                    now,
                    ADMIN));
        }
    }

    @Test
    void definitionsExportAndImportPortableJsonAndYaml() throws Exception {
        MockHttpSession owner = signIn();
        MockHttpSession observer = signIn(OBSERVER, OBSERVER_SECRET);
        String pipelineId = createPipeline(owner, "portable-source");

        mvc.perform(get("/api/v1/pipelines/{id}/export", pipelineId)
                        .param("format", "json")
                        .session(owner))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.name").value("portable-source"))
                .andExpect(jsonPath("$.id").doesNotExist());
        MvcResult yamlExport = mvc.perform(get("/api/v1/pipelines/{id}/export", pipelineId)
                        .param("format", "yaml")
                        .session(owner))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/yaml"))
                .andReturn();
        assertTrue(yamlExport.getResponse().getContentAsString().contains("name: portable-source"));

        String yaml = """
                name: yaml-import
                description: imported draft
                enabled: true
                formatVersion: 1
                stages:
                  - stageKey: build-app
                    kind: BUILD
                    config:
                      buildConfigId: %s
                """.formatted(buildConfigId);
        MockMultipartFile file = new MockMultipartFile(
                "file", "pipeline.yaml", "application/yaml", yaml.getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/v1/pipelines/import")
                        .file(file)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("yaml-import"))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.graphEditorEnabled").value(true));
        mvc.perform(multipart("/api/v1/pipelines/import")
                        .file(file)
                        .session(observer)
                        .with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/pipelines/{id}/export", pipelineId).session(observer))
                .andExpect(status().isForbidden());
    }

    @Test
    void definitionRevisionsCanBeListedReadAndRestored() throws Exception {
        MockHttpSession owner = signIn();
        MockHttpSession observer = signIn(OBSERVER, OBSERVER_SECRET);
        String pipelineId = createPipeline(owner, "revision-source");
        mvc.perform(put("/api/v1/pipelines/{id}", pipelineId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pipelineBody("revision-renamed")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.definitionVersion").value(2));

        mvc.perform(get("/api/v1/pipelines/{id}/revisions", pipelineId).session(observer))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/pipelines/{id}/revisions", pipelineId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.records[0].version").value(2))
                .andExpect(jsonPath("$.records[1].version").value(1));
        mvc.perform(get("/api/v1/pipelines/{id}/revisions/{version}", pipelineId, 1)
                        .session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.definitionSnapshot.name").value("revision-source"))
                .andExpect(jsonPath("$.definitionSnapshot.stages[0].stageKey").value("build-app"));
        mvc.perform(post("/api/v1/pipelines/{id}/revisions/{version}/restore", pipelineId, 1)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"changeSummary\":\"rollback release\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("revision-source"))
                .andExpect(jsonPath("$.definitionVersion").value(3));
        mvc.perform(get("/api/v1/pipelines/{id}/revisions/{version}", pipelineId, 3)
                        .session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changeSummary").value("rollback release"));
    }

    @Test
    void simulationPersistsAPredictionWithoutCreatingARun() throws Exception {
        MockHttpSession owner = signIn();
        MockHttpSession observer = signIn(OBSERVER, OBSERVER_SECRET);
        String pipelineId = createPipeline(owner, "simulation-api");
        long before = pipelines
                .runHistory(TenantId.STANDALONE.value(), UUID.fromString(pipelineId), null, 20)
                .records()
                .size();

        mvc.perform(post("/api/v1/pipelines/{id}/simulate", pipelineId)
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/pipelines/{id}/simulate", pipelineId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"statuses\":{\"build-app\":\"FAILED\"},\"dryRun\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.simulationId").exists())
                .andExpect(jsonPath("$.readyWaves[0][0]").value("build-app"))
                .andExpect(jsonPath("$.dryRun").value(true))
                .andExpect(jsonPath("$.warnings[0]").value("SIMULATED_FAILURE: build-app"));
        assertEquals(
                before,
                pipelines
                        .runHistory(TenantId.STANDALONE.value(), UUID.fromString(pipelineId), null, 20)
                        .records()
                        .size());
    }

    @Test
    void dryRunCreatesAMarkedRunWithoutExecutingItInTheController() throws Exception {
        MockHttpSession owner = signIn();
        String pipelineId = createPipeline(owner, "dry-run-api");
        String runId = JsonPath.read(
                mvc.perform(post("/api/v1/pipelines/{id}/runs", pipelineId)
                                .session(owner)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"triggerSource\":\"MANUAL\",\"dryRun\":true}"))
                        .andExpect(status().isAccepted())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.id");
        var run = pipelines
                .findRun(TenantId.STANDALONE.value(), UUID.fromString(runId))
                .orElseThrow();
        assertEquals(
                com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode.DRY_RUN,
                run.execution().executionMode());
        assertTrue(run.definitionSnapshotJson().contains("\"executionMode\":\"DRY_RUN\""));
    }

    @Test
    void anObserverSeesTheListAndNothingBehindIt() throws Exception {
        MockHttpSession owner = signIn();
        MockHttpSession observer = signIn(OBSERVER, OBSERVER_SECRET);
        String pipelineId = createPipeline(owner, "observer-scope");
        String runId = startRun(owner, pipelineId);

        mvc.perform(get("/api/v1/pipelines").session(observer).param("name", "observer-scope"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].name").value("observer-scope"))
                // The list is a status board for the observer: the definition version and the active run id
                // are detail facts and are answered as absent rather than as zero.
                .andExpect(jsonPath("$.records[0].definitionVersion").value(0))
                .andExpect(jsonPath("$.records[0].activeRunId").doesNotExist());

        mvc.perform(get("/api/v1/pipelines/{id}", pipelineId).session(observer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/api/v1/pipeline-runs/{runId}", runId).session(observer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/stages", runId).session(observer))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/stages/{stageId}/logs", runId, UUID.randomUUID())
                        .session(observer))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/artifacts", runId).session(observer))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/artifacts/{artifactId}/manifest", runId, UUID.randomUUID())
                        .session(observer))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/artifacts/{artifactId}/download", runId, UUID.randomUUID())
                        .param("path", "app.jar")
                        .session(observer))
                .andExpect(status().isForbidden());

        // Run history is the one run surface READ_PIPELINES already covers; the run ids inside it are detail
        // facts, so the observer sees the timeline without the handle that opens each run.
        mvc.perform(get("/api/v1/pipelines/{id}/runs", pipelineId).session(observer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].runNo").value(1))
                .andExpect(jsonPath("$.records[0].id").doesNotExist());
    }

    @Test
    void aDetailedReaderCanFollowPersistedLogsAndDownloadAnIndexedArtifact() throws Exception {
        MockHttpSession owner = signIn();
        String pipelineId = createPipeline(owner, "logs-and-artifacts");
        String runId = startRun(owner, pipelineId);
        UUID artifactRunnerId = UUID.randomUUID();
        Instant now = Instant.now();
        agents.save(new AgentRecord(
                new AgentId(artifactRunnerId), TenantId.STANDALONE, "pipeline-runner", "00", "1.0", now, now, null));
        var run = pipelines
                .findRun(TenantId.STANDALONE.value(), UUID.fromString(runId))
                .orElseThrow();
        var definition = pipelines
                .findDefinition(TenantId.STANDALONE.value(), UUID.fromString(pipelineId))
                .orElseThrow();
        var definitionStage = definition.stages().getFirst();
        Instant startedAt = Instant.parse("2026-11-26T00:00:00Z");
        var stage = new PipelineStageRun(
                UUID.randomUUID(),
                TenantId.STANDALONE.value(),
                run.id(),
                definitionStage.id(),
                definitionStage.stageKey(),
                1,
                "",
                PipelineTargetKind.RUNNER,
                null,
                PipelineStageStatus.QUEUED,
                definitionStage.configVersion(),
                definitionStage.configJson(),
                definitionStage.configJson(),
                null,
                null,
                null,
                null,
                null,
                null,
                artifactRunnerId,
                1,
                0,
                0,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                startedAt,
                startedAt);
        pipelines.createStage(stage, run.fencingToken());
        assertTrue(pipelines.startStage(
                TenantId.STANDALONE.value(), stage.id(), run.fencingToken(), startedAt, startedAt.plusSeconds(60)));
        String log = "{\"seq\":1,\"stream\":\"STDOUT\",\"text\":\"first\"}\n"
                + "{\"seq\":2,\"stream\":\"STDOUT\",\"text\":\"second\"}\n";
        pipelines.appendLog(
                TenantId.STANDALONE.value(),
                run.id(),
                stage.id(),
                run.fencingToken(),
                1,
                2,
                log,
                log.getBytes(StandardCharsets.UTF_8).length,
                startedAt);
        assertTrue(pipelines.finishStage(
                TenantId.STANDALONE.value(),
                run.id(),
                stage.id(),
                run.fencingToken(),
                PipelineStageStatus.SUCCEEDED,
                null,
                null,
                null,
                startedAt.plusSeconds(1)));

        when(pulls.pull(any(), any())).thenAnswer(invocation -> {
            FilePullGateway.FilePull pull = invocation.getArgument(1);
            byte[] bytes = pull.relativePath().endsWith("manifest.txt")
                    ? "v2\nfile app.jar 9\n".getBytes(StandardCharsets.UTF_8)
                    : "artifact!".getBytes(StandardCharsets.UTF_8);
            Files.write(pull.destination(), bytes);
            return new FilePullGateway.Pulled(pull.destination(), bytes.length, OpaqueBytes.fromHex("a".repeat(64)));
        });
        var artifact = new PipelineArtifactIndex(
                UUID.randomUUID(),
                TenantId.STANDALONE.value(),
                run.id(),
                stage.id(),
                UUID.randomUUID(),
                buildConfigId,
                1,
                artifactRunnerId,
                "artifacts/" + buildConfigId + "/1",
                buildConfigId + "/1/manifest.txt",
                "a".repeat(64),
                1,
                9,
                Instant.now().plusSeconds(3600),
                startedAt);
        pipelines.createArtifact(artifact, run.fencingToken());

        mvc.perform(get("/api/v1/pipeline-runs/{runId}/stages/{stageRunId}/logs", runId, stage.id())
                        .session(owner)
                        .param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entries.length()").value(1))
                .andExpect(jsonPath("$.nextSeq").value(2))
                .andExpect(jsonPath("$.done").value(false));
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/stages/{stageRunId}/logs", runId, stage.id())
                        .session(owner)
                        .param("afterSeq", "2")
                        .param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entries.length()").value(1))
                .andExpect(jsonPath("$.nextSeq").value(3))
                .andExpect(jsonPath("$.done").value(true));
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/artifacts", runId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(artifact.id().toString()))
                .andExpect(jsonPath("$[0].status").value("AVAILABLE"));
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/artifacts/{artifactId}/manifest", runId, artifact.id())
                        .session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entries[0].name").value("app.jar"))
                .andExpect(jsonPath("$.hasMore").value(false));
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/artifacts/{artifactId}/download", runId, artifact.id())
                        .session(owner)
                        .param("path", "app.jar"))
                .andExpect(status().isOk())
                .andExpect(result -> assertArrayEquals(
                        "artifact!".getBytes(StandardCharsets.UTF_8),
                        result.getResponse().getContentAsByteArray()));

        agents.markRevoked(TenantId.STANDALONE, new AgentId(artifactRunnerId), Instant.now());
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/artifacts/{artifactId}/manifest", runId, artifact.id())
                        .session(owner))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("ARTIFACT_EXPIRED"));
    }

    @Test
    void theStageViewExposesWhenACancellationWasAcknowledged() throws Exception {
        MockHttpSession owner = signIn();
        String pipelineId = createPipeline(owner, "cancel-ack-time");
        String runId = startRun(owner, pipelineId);
        var run = pipelines
                .findRun(TenantId.STANDALONE.value(), UUID.fromString(runId))
                .orElseThrow();
        var definition = pipelines
                .findDefinition(TenantId.STANDALONE.value(), UUID.fromString(pipelineId))
                .orElseThrow();
        var definitionStage = definition.stages().getFirst();
        Instant startedAt = Instant.parse("2026-11-26T00:00:00Z");
        Instant acknowledgedAt = startedAt.plusSeconds(7);
        var stage = new PipelineStageRun(
                UUID.randomUUID(),
                TenantId.STANDALONE.value(),
                run.id(),
                definitionStage.id(),
                definitionStage.stageKey(),
                1,
                "",
                PipelineTargetKind.RUNNER,
                null,
                PipelineStageStatus.QUEUED,
                definitionStage.configVersion(),
                definitionStage.configJson(),
                definitionStage.configJson(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                0,
                0,
                0,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                startedAt,
                startedAt);
        pipelines.createStage(stage, run.fencingToken());
        assertTrue(pipelines.startStage(
                TenantId.STANDALONE.value(), stage.id(), run.fencingToken(), startedAt, startedAt.plusSeconds(60)));
        assertTrue(pipelines.requestStageCancel(TenantId.STANDALONE.value(), stage.id(), "ack-token", startedAt));
        assertTrue(pipelines.acknowledgeStageCancel(
                TenantId.STANDALONE.value(),
                run.id(),
                stage.id(),
                stage.attempt(),
                "ack-token",
                PipelineCancelResult.EXITED,
                true,
                false,
                acknowledgedAt));

        mvc.perform(get("/api/v1/pipeline-runs/{runId}/stages", runId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].cancelAckResult").value("EXITED"))
                .andExpect(jsonPath("$[0].cancelAckAtEpochMillis").value(acknowledgedAt.toEpochMilli()));
    }

    @Test
    void aCallerInAnotherTenantGetsNotFoundRatherThanForbidden() throws Exception {
        MockHttpSession owner = signIn();
        String pipelineId = createPipeline(owner, "cross-tenant");
        String runId = startRun(owner, pipelineId);

        // Founding and selecting a tenant are identity's routes after the split; this service only needs to
        // stand the session in another tenant, which is what the gateway-delivered principal carries.
        TenantId elsewhere = new TenantId(UUID.randomUUID());
        tenants.create(elsewhere, "pipeline elsewhere", Instant.now());
        PipelineBoundaryAuth.select(owner, elsewhere);

        // 404 rather than 403: a refusal that distinguished "not yours" from "not there" would answer whether
        // an id exists in somebody else's tenant.
        mvc.perform(get("/api/v1/pipelines/{id}", pipelineId).session(owner))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PIPELINE_NOT_FOUND"));
        mvc.perform(get("/api/v1/pipeline-runs/{runId}", runId).session(owner))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PIPELINE_NOT_FOUND"));
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/stages", runId).session(owner))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/stages/{stageId}/logs", runId, UUID.randomUUID())
                        .session(owner))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/artifacts", runId).session(owner))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/pipeline-runs/{runId}/cancel", runId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PIPELINE_NOT_FOUND"));
    }

    @Test
    void patchTogglesEnabledAndADisabledDefinitionRefusesToStart() throws Exception {
        MockHttpSession owner = signIn();
        MockHttpSession operator = signIn(OPERATOR, OPERATOR_SECRET);
        MockHttpSession observer = signIn(OBSERVER, OBSERVER_SECRET);
        String pipelineId = createPipeline(owner, "toggle");

        mvc.perform(patch("/api/v1/pipelines/{id}", pipelineId)
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isForbidden());

        // The body has to say what it wants: a missing field is a refusal, not a silent disable.
        mvc.perform(patch("/api/v1/pipelines/{id}", pipelineId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(patch("/api/v1/pipelines/{id}", UUID.randomUUID())
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PIPELINE_NOT_FOUND"));

        mvc.perform(patch("/api/v1/pipelines/{id}", pipelineId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));

        mvc.perform(post("/api/v1/pipelines/{id}/runs", pipelineId)
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"triggerSource\":\"MANUAL\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PIPELINE_DISABLED"));

        mvc.perform(patch("/api/v1/pipelines/{id}", pipelineId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));

        String runId = startRun(operator, pipelineId);
        // A second start while the first is still queued is the active-slot guard, and it names the run that
        // won instead of leaving the caller to read the history.
        mvc.perform(post("/api/v1/pipelines/{id}/runs", pipelineId)
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"triggerSource\":\"MANUAL\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PIPELINE_CONFLICT"))
                .andExpect(jsonPath("$.activeRunId").value(runId));
    }

    @Test
    void cancellationAnswersTheDocumentedStatuses() throws Exception {
        MockHttpSession owner = signIn();
        String pipelineId = createPipeline(owner, "cancel-matrix");
        String runId = startRun(owner, pipelineId);

        mvc.perform(post("/api/v1/pipeline-runs/{runId}/cancel", runId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.outcome").value("ACCEPTED"))
                .andExpect(jsonPath("$.cancelRequestedAtEpochMillis").isNumber())
                .andExpect(jsonPath("$.cancelRequestedAt").doesNotExist());
        mvc.perform(post("/api/v1/pipeline-runs/{runId}/cancel", runId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("CANCELLING"));

        String terminalPipeline = createPipeline(owner, "cancel-terminal");
        String terminalRun = startRun(owner, terminalPipeline);
        // A queued run cannot succeed; the executor claims it before it writes a verdict, and so does this.
        assertTrue(pipelines.claimRun(
                TenantId.STANDALONE.value(),
                UUID.fromString(terminalRun),
                0L,
                "test",
                Instant.now().plusSeconds(90),
                Instant.now()));
        assertTrue(pipelines.finishRun(
                TenantId.STANDALONE.value(),
                UUID.fromString(terminalRun),
                1L,
                PipelineRunStatus.SUCCEEDED,
                null,
                null,
                Instant.now()));
        mvc.perform(post("/api/v1/pipeline-runs/{runId}/cancel", terminalRun)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RUN_NOT_CANCELLABLE"));

        mvc.perform(post("/api/v1/pipeline-runs/{runId}/cancel", UUID.randomUUID())
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PIPELINE_NOT_FOUND"));
    }

    @Test
    void startAndCopyRefuseMissingOrNonManualInput() throws Exception {
        MockHttpSession owner = signIn();
        String pipelineId = createPipeline(owner, "input-boundaries");

        mvc.perform(post("/api/v1/pipelines/{id}/runs", pipelineId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(post("/api/v1/pipelines/{id}/runs", pipelineId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"triggerSource\":\"CRON\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(post("/api/v1/pipelines/{id}/copy", pipelineId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(post("/api/v1/pipelines/{id}/copy", pipelineId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void aDuplicateNameIsTheConflictAndADeletedNameStaysReserved() throws Exception {
        MockHttpSession owner = signIn();
        String pipelineId = createPipeline(owner, "reserved-name");

        mvc.perform(post("/api/v1/pipelines")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pipelineBody("reserved-name")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAME_TAKEN"));

        mvc.perform(delete("/api/v1/pipelines/{id}", pipelineId).session(owner).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/pipelines/{id}", pipelineId).session(owner)).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/pipelines")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pipelineBody("reserved-name")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAME_TAKEN"));
    }

    @Test
    void aMissingReferenceOrAnEmptyDefinitionIsRefusedBeforeAnythingIsWritten() throws Exception {
        MockHttpSession owner = signIn();

        mvc.perform(post("/api/v1/pipelines")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"missing-build\",\"enabled\":true,\"stages\":[{\"stageKey\":\"build\","
                                + "\"kind\":\"BUILD\",\"positionIndex\":0,\"configVersion\":1,"
                                + "\"config\":{\"buildConfigId\":\"" + UUID.randomUUID() + "\"},"
                                + "\"failurePolicy\":\"STOP\",\"runIf\":\"ON_SUCCESS\",\"timeoutSeconds\":60,"
                                + "\"enabled\":true}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("STAGE_REF_INVALID"));
        mvc.perform(post("/api/v1/pipelines")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"no-stages\",\"enabled\":true,\"stages\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("STAGE_REF_INVALID"));

        mvc.perform(get("/api/v1/pipelines").session(owner).param("name", "missing-build"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records").isEmpty());
    }

    @Test
    void aRerunOfATerminalRunUsesTheStoredSnapshot() throws Exception {
        MockHttpSession owner = signIn();
        String pipelineId = createPipeline(owner, "rerun-snapshot");
        String runId = startRun(owner, pipelineId);
        assertTrue(pipelines.claimRun(
                TenantId.STANDALONE.value(),
                UUID.fromString(runId),
                0L,
                "test",
                Instant.now().plusSeconds(90),
                Instant.now()));
        assertTrue(pipelines.finishRun(
                TenantId.STANDALONE.value(),
                UUID.fromString(runId),
                1L,
                PipelineRunStatus.FAILED,
                "BUILD_FAILED",
                "the build failed",
                Instant.now()));

        MvcResult rerun = mvc.perform(post("/api/v1/pipeline-runs/{runId}/rerun", runId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isAccepted())
                .andReturn();
        String rerunId = JsonPath.read(rerun.getResponse().getContentAsString(), "$.id");

        mvc.perform(get("/api/v1/pipeline-runs/{runId}", rerunId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rerunOf").value(runId))
                .andExpect(jsonPath("$.status").value("QUEUED"));

        // A run that is not terminal is not rerunnable; the pair of refusals is the whole contract of the
        // endpoint, and both arrive through the pipeline advice rather than as a 500.
        mvc.perform(post("/api/v1/pipeline-runs/{runId}/rerun", rerunId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PIPELINE_CONFLICT"));
    }

    @Test
    void manualStageRetryIsIdempotentAndReturnsTheNextAttempt() throws Exception {
        MockHttpSession owner = signIn();
        MvcResult created = mvc.perform(post("/api/v1/pipelines")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(v2PipelineBody("v2-manual-retry")))
                .andExpect(status().isCreated())
                .andReturn();
        String pipelineId = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
        MvcResult started = mvc.perform(post("/api/v1/pipelines/{id}/runs", pipelineId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"triggerSource\":\"MANUAL\",\"parameters\":{\"env\":\"prod\"}}"))
                .andExpect(status().isAccepted())
                .andReturn();
        String runId = JsonPath.read(started.getResponse().getContentAsString(), "$.id");
        var run = pipelines
                .findRun(TenantId.STANDALONE.value(), UUID.fromString(runId))
                .orElseThrow();
        assertTrue(pipelines.claimRun(
                TenantId.STANDALONE.value(), run.id(), 0L, "test", Instant.now().plusSeconds(90), Instant.now()));
        run = pipelines.findRun(TenantId.STANDALONE.value(), run.id()).orElseThrow();
        var definition = pipelines
                .findDefinition(TenantId.STANDALONE.value(), UUID.fromString(pipelineId))
                .orElseThrow();
        var definitionStage = definition.stages().getFirst();
        Instant now = Instant.now();
        var aggregate = new PipelineStageRun(
                UUID.randomUUID(),
                TenantId.STANDALONE.value(),
                run.id(),
                definitionStage.id(),
                definitionStage.stageKey(),
                0,
                "",
                null,
                null,
                PipelineStageStatus.FAILED,
                definitionStage.configVersion(),
                definitionStage.configJson(),
                "{}",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                1,
                0,
                0,
                false,
                0,
                "BUILD_FAILED",
                "failed",
                null,
                null,
                null,
                null,
                null,
                null,
                now,
                now,
                now,
                now,
                PipelineStageExecution.aggregate(1, null));
        pipelines.createStage(aggregate, run.fencingToken());
        assertTrue(pipelines.finishRun(
                TenantId.STANDALONE.value(),
                run.id(),
                run.fencingToken(),
                PipelineRunStatus.FAILED,
                "BUILD_FAILED",
                "failed",
                now));

        mvc.perform(post("/api/v1/pipeline-runs/{runId}/stages/{stageRunId}/retry", runId, aggregate.id())
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PIPELINE_STAGE_NOT_RETRYABLE"));

        for (int replay = 0; replay < 2; replay++) {
            mvc.perform(post("/api/v1/pipeline-runs/{runId}/stages/{stageRunId}/retry", runId, aggregate.id())
                            .session(owner)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"idempotencyKey\":\"retry-stage-1\"}"))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.runId").value(runId))
                    .andExpect(jsonPath("$.stageRunId").value(aggregate.id().toString()))
                    .andExpect(jsonPath("$.attempt").value(2));
        }

        mvc.perform(get("/api/v1/pipeline-runs/{runId}/stages", runId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].rowRole").value("AGGREGATE"))
                .andExpect(jsonPath("$[0].instanceKey").value(""))
                .andExpect(jsonPath("$[0].matrixValuesJson").isString())
                .andExpect(jsonPath("$[0].parentStageRunId").value(nullValue()));
    }

    @Test
    void onlyAConfiguredApproverCanDecideAPausedGate() throws Exception {
        MockHttpSession owner = signIn();
        MockHttpSession operator = signIn(OPERATOR, OPERATOR_SECRET);
        MockHttpSession observer = signIn(OBSERVER, OBSERVER_SECRET);
        UUID approver = users.findByLogin(OPERATOR).orElseThrow().id();
        String body = "{\"name\":\"approval-api\",\"stages\":[{\"stageKey\":\"approval\",\"kind\":\"APPROVAL\","
                + "\"positionIndex\":0,\"configVersion\":1,\"config\":{\"approverIds\":[\"" + approver
                + "\"],\"approvalTimeoutSeconds\":600,\"approvalTimeoutAction\":\"FAIL\"},"
                + "\"failurePolicy\":\"STOP\",\"runIf\":\"ON_SUCCESS\",\"timeoutSeconds\":600,\"enabled\":true}]}";
        MvcResult created = mvc.perform(post("/api/v1/pipelines")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        String pipelineId = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
        String runId = startRun(operator, pipelineId);
        String stageRunId = pauseApproval(runId, approver);
        mvc.perform(get("/api/v1/pipeline-runs/{runId}", runId).session(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAUSED"));

        mvc.perform(post("/api/v1/pipeline-runs/{runId}/stages/{stageRunId}/approve", runId, stageRunId)
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/pipeline-runs/{runId}/stages/{stageRunId}/approve", runId, stageRunId)
                        .session(signIn())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("APPROVAL_DENIED"));
        mvc.perform(post("/api/v1/pipeline-runs/{runId}/stages/{stageRunId}/approve", runId, stageRunId)
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"approved\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
    }

    @Test
    void signedPipelineHooksStartOnceAndRejectReplayOrTampering() throws Exception {
        MockHttpSession owner = signIn();
        String pipelineId = createPipeline(owner, "hooked-pipeline");
        MvcResult configured = mvc.perform(put("/api/v1/pipelines/{id}/triggers/hook", pipelineId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"minIntervalSeconds\":0}"))
                .andExpect(status().isOk())
                .andReturn();
        String hookId = JsonPath.read(configured.getResponse().getContentAsString(), "$.trigger.id");
        String secret = JsonPath.read(configured.getResponse().getContentAsString(), "$.secret");
        long timestamp = Instant.now().getEpochSecond();
        String body = "{\"event\":\"release\"}";
        String signature = BuildHookSignature.sign(secret, timestamp, body);

        mvc.perform(post("/api/v1/pipeline-hooks/{hookId}", hookId)
                        .header("X-LightningPom-Timestamp", timestamp)
                        .header("X-LightningPom-Signature", signature)
                        .header("X-LightningPom-Event-Id", "event-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").exists());
        mvc.perform(post("/api/v1/pipeline-hooks/{hookId}", hookId)
                        .header("X-LightningPom-Timestamp", timestamp)
                        .header("X-LightningPom-Signature", signature)
                        .header("X-LightningPom-Event-Id", "event-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("PIPELINE_HOOK_REPLAY"));
        mvc.perform(post("/api/v1/pipeline-hooks/{hookId}", hookId)
                        .header("X-LightningPom-Timestamp", timestamp)
                        .header("X-LightningPom-Signature", signature)
                        .header("X-LightningPom-Event-Id", "event-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"event\":\"tampered\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void templateStagesInheritTheDefinitionDefaultFailurePolicy() throws Exception {
        MockHttpSession owner = signIn();
        String body = "{\"name\":\"continue-template\",\"formatVersion\":2,"
                + "\"defaultFailurePolicy\":\"CONTINUE\",\"stages\":[{"
                + "\"stageKey\":\"build-app\",\"kind\":\"BUILD\",\"config\":{\"buildConfigId\":\""
                + buildConfigId + "\"},\"timeoutSeconds\":60,\"enabled\":true}]}";
        mvc.perform(post("/api/v1/pipeline-templates")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.defaultFailurePolicy").value("CONTINUE"))
                .andExpect(jsonPath("$.stages[0].failurePolicy").value("CONTINUE"));
    }

    @Test
    void aDefinitionCanBeSavedAsATenantTemplateAndInstantiated() throws Exception {
        MockHttpSession owner = signIn();
        MockHttpSession observer = signIn(OBSERVER, OBSERVER_SECRET);
        String pipelineId = createPipeline(owner, "template-source");
        MvcResult saved = mvc.perform(post("/api/v1/pipelines/{id}/templates", pipelineId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"release-template\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String templateId = JsonPath.read(saved.getResponse().getContentAsString(), "$.id");

        mvc.perform(get("/api/v1/pipeline-templates/{id}", templateId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("release-template"))
                .andExpect(jsonPath("$.templateVersion").value(1))
                .andExpect(jsonPath("$.stages[0].kind").value("BUILD"));
        mvc.perform(get("/api/v1/pipeline-templates/{id}", templateId).session(observer))
                .andExpect(status().isForbidden());

        MvcResult instantiated = mvc.perform(post("/api/v1/pipeline-templates/{id}/instantiate", templateId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"release-from-template\",\"enabled\":true}"))
                .andExpect(status().isCreated())
                .andReturn();
        String definitionId = JsonPath.read(instantiated.getResponse().getContentAsString(), "$.id");
        mvc.perform(get("/api/v1/pipelines/{id}", definitionId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("release-from-template"))
                .andExpect(jsonPath("$.definitionVersion").value(1));
    }

    private String pauseApproval(String runId, UUID approver) {
        Instant now = Instant.now();
        var run = pipelines
                .findRun(TenantId.STANDALONE.value(), UUID.fromString(runId))
                .orElseThrow();
        assertTrue(pipelines.claimRun(
                TenantId.STANDALONE.value(), run.id(), 0, "approval-test", now.plusSeconds(90), now));
        run = pipelines.findRun(TenantId.STANDALONE.value(), run.id()).orElseThrow();
        var definition = pipelines
                .findDefinition(TenantId.STANDALONE.value(), run.definitionId())
                .orElseThrow();
        var config = definition.stages().getFirst();
        var stage = new PipelineStageRun(
                UUID.randomUUID(),
                TenantId.STANDALONE.value(),
                run.id(),
                config.id(),
                config.stageKey(),
                1,
                "",
                null,
                null,
                PipelineStageStatus.QUEUED,
                config.configVersion(),
                config.configJson(),
                "{}",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                1,
                0,
                0,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                now,
                now);
        pipelines.createStage(stage, run.fencingToken());
        assertTrue(pipelines.startStage(
                TenantId.STANDALONE.value(), stage.id(), run.fencingToken(), now, now.plusSeconds(600)));
        approvals.create(
                new PipelineApproval(
                        UUID.randomUUID(),
                        TenantId.STANDALONE.value(),
                        stage.id(),
                        PipelineApprovalStatus.PENDING,
                        now,
                        now.plusSeconds(600),
                        List.of(approver),
                        null,
                        null,
                        null),
                run.fencingToken());
        assertTrue(pipelines.pauseForApproval(
                TenantId.STANDALONE.value(),
                run.id(),
                stage.id(),
                run.fencingToken(),
                now.plusSeconds(600),
                now.plusSeconds(630),
                now));
        return stage.id().toString();
    }

    @Test
    void v2DefinitionsValidateCopyAndExposeTheirGraphWithoutStarting() throws Exception {
        MockHttpSession owner = signIn();
        String body = v2PipelineBody("v2-graph");
        MvcResult created = mvc.perform(post("/api/v1/pipelines")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.formatVersion").value(2))
                .andExpect(jsonPath("$.maxParallelStages").value(12))
                .andExpect(jsonPath("$.parameters[0].enum[0]").value("staging"))
                .andExpect(jsonPath("$.stages[1].dependsOn[0].stageKey").value("build-app"))
                .andExpect(jsonPath("$.stages[1].failurePolicy").value("STOP_PIPELINE"))
                .andReturn();
        String id = JsonPath.read(created.getResponse().getContentAsString(), "$.id");

        mvc.perform(post("/api/v1/pipelines/{id}/validate", id)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.formatVersion").value(2));

        mvc.perform(post("/api/v1/pipelines/{id}/copy", id)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"v2-graph-copy\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.formatVersion").value(2))
                .andExpect(jsonPath("$.stages[1].dependsOn[0].stageKey").value("build-app"));

        mvc.perform(get("/api/v1/pipelines")
                        .session(owner)
                        .param("formatVersion", "2")
                        .param("name", "v2-graph"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));

        mvc.perform(post("/api/v1/pipelines/{id}/runs", id)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"triggerSource\":\"MANUAL\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("PIPELINE_CONDITION_INVALID"));
    }

    @Test
    void v2StartFreezesParametersPriorityAndTheGraphView() throws Exception {
        MockHttpSession owner = signIn();
        String definitionId = JsonPath.read(
                mvc.perform(post("/api/v1/pipelines")
                                .session(owner)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(v2PipelineBody("v2-start")))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.id");
        String body = "{\"triggerSource\":\"MANUAL\",\"parameters\":{\"env\":\"prod\"},"
                + "\"priority\":2,\"idempotencyKey\":\"v2-start-1\"}";
        MvcResult accepted = mvc.perform(post("/api/v1/pipelines/{id}/runs", definitionId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted())
                .andReturn();
        String runId = JsonPath.read(accepted.getResponse().getContentAsString(), "$.id");

        mvc.perform(get("/api/v1/pipeline-runs/{runId}", runId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.formatVersion").value(2))
                .andExpect(jsonPath("$.executionMode").value("EXECUTE"))
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.activeSlot").value(nullValue()))
                .andExpect(jsonPath("$.concurrencyKey").value("deploy-prod"))
                .andExpect(jsonPath("$.queueState").value("WAITING"))
                .andExpect(jsonPath("$.parameters.env").value("prod"));
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/graph", runId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nodes[0].id").isNotEmpty())
                .andExpect(jsonPath("$.nodes[0].stageKey").value("build-app"))
                .andExpect(jsonPath("$.nodes[0].status").value("PENDING"))
                .andExpect(jsonPath("$.nodes[0].blockingReason").value("WAITING_DEPENDENCIES"))
                .andExpect(jsonPath("$.nodes[1].status").value("PENDING"))
                .andExpect(jsonPath("$.edges[0].from").isNotEmpty())
                .andExpect(jsonPath("$.edges[0].to").isNotEmpty())
                .andExpect(jsonPath("$.edges[0].fromStageKey").value("build-app"))
                .andExpect(jsonPath("$.edges[0].toStageKey").value("package"))
                .andExpect(jsonPath("$.edges[0].state").value("WAITING"));

        mvc.perform(post("/api/v1/pipelines/{id}/runs", definitionId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(runId));
        mvc.perform(post("/api/v1/pipelines/{id}/runs", definitionId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body.replace("\"prod\"", "\"staging\"")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PIPELINE_IDEMPOTENCY_CONFLICT"));

        var run = pipelines
                .findRun(TenantId.STANDALONE.value(), UUID.fromString(runId))
                .orElseThrow();
        Instant now = Instant.now();
        assertTrue(pipelines.claimRun(
                TenantId.STANDALONE.value(), run.id(), run.fencingToken(), "test-instance", now.plusSeconds(90), now));
        mvc.perform(post("/api/v1/pipeline-runs/{runId}/pause", runId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"operator hold\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAUSED"));
        mvc.perform(post("/api/v1/pipeline-runs/{runId}/resume", runId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RUNNING"));

        var running = pipelines
                .findRun(TenantId.STANDALONE.value(), UUID.fromString(runId))
                .orElseThrow();
        assertTrue(pipelines.finishRun(
                TenantId.STANDALONE.value(),
                run.id(),
                running.fencingToken(),
                PipelineRunStatus.FAILED,
                "TEST_FAILURE",
                null,
                Instant.now()));
        MvcResult retried = mvc.perform(post("/api/v1/pipeline-runs/{runId}/retry", runId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"useCurrentDefinition\":false}"))
                .andExpect(status().isAccepted())
                .andReturn();
        String retryId = JsonPath.read(retried.getResponse().getContentAsString(), "$.id");
        mvc.perform(get("/api/v1/pipeline-runs/{runId}", retryId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rerunOf").value(runId))
                .andExpect(jsonPath("$.parameters.env").value("prod"));
    }

    @Test
    void v2TemplatesPreserveOptionsAndInstantiateTheSameGraph() throws Exception {
        MockHttpSession owner = signIn();
        String definitionId = JsonPath.read(
                mvc.perform(post("/api/v1/pipelines")
                                .session(owner)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(v2PipelineBody("v2-template-source")))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.id");
        String templateId = JsonPath.read(
                mvc.perform(post("/api/v1/pipelines/{id}/templates", definitionId)
                                .session(owner)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"v2-template\",\"description\":\"\"}"))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.id");

        mvc.perform(get("/api/v1/pipeline-templates/{id}", templateId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.formatVersion").value(2))
                .andExpect(jsonPath("$.maxParallelStages").value(12))
                .andExpect(jsonPath("$.stages[1].dependsOn[0].stageKey").value("build-app"));

        String instantiatedId = JsonPath.read(
                mvc.perform(post("/api/v1/pipeline-templates/{id}/instantiate", templateId)
                                .session(owner)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"template-copy\",\"enabled\":true}"))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.id");

        mvc.perform(get("/api/v1/pipelines/{id}", instantiatedId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.formatVersion").value(2))
                .andExpect(jsonPath("$.parameters[0].enum[0]").value("staging"))
                .andExpect(jsonPath("$.stages[1].dependsOn[0].stageKey").value("build-app"));
    }

    @Test
    void v2GraphAndFormatRefusalsUseTheNewErrorCodes() throws Exception {
        MockHttpSession owner = signIn();
        String invalidGraph = v2PipelineBody("invalid-graph")
                .replace(
                        "\"stageKey\":\"build-app\",\"kind\":\"BUILD\",\"positionIndex\":0",
                        "\"stageKey\":\"build-app\",\"kind\":\"BUILD\",\"positionIndex\":0,"
                                + "\"dependsOn\":[{\"stageKey\":\"build-app\"}]");

        mvc.perform(post("/api/v1/pipelines")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidGraph))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("PIPELINE_GRAPH_INVALID"));

        mvc.perform(post("/api/v1/pipelines")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(v2PipelineBody("future-format").replace("\"formatVersion\":2", "\"formatVersion\":3")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PIPELINE_FORMAT_UNSUPPORTED"));
    }

    @Test
    void upgradeFormatReturnsANonPersistentV2Draft() throws Exception {
        MockHttpSession owner = signIn();
        String id = createPipeline(owner, "legacy-upgrade");

        mvc.perform(post("/api/v1/pipelines/{id}/upgrade-format", id)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toVersion\":2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.formatVersion").value(2))
                .andExpect(jsonPath("$.stages[0].failurePolicy").value("STOP_PIPELINE"))
                .andExpect(jsonPath("$.stages[0].dependsOn").isEmpty());

        mvc.perform(get("/api/v1/pipelines/{id}", id).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.formatVersion").value(1));
    }

    @Test
    void sameTenantChainsCanBeConfiguredListedPatchedDeletedAndReadAsEvents() throws Exception {
        MockHttpSession owner = signIn();
        MockHttpSession observer = signIn(OBSERVER, OBSERVER_SECRET);
        String upstream = createV2Pipeline(owner, "chain-upstream");
        String downstream = createV2Pipeline(owner, "chain-downstream");
        String body = "{\"downstreamDefinitionId\":\"" + downstream
                + "\",\"parameterMapping\":{\"env\":\"params.env\"},\"onStatus\":\"SUCCEEDED\","
                + "\"onBusy\":\"QUEUE\",\"queueTtlSeconds\":120,\"enabled\":true}";
        MvcResult created = mvc.perform(post("/api/v1/pipelines/{id}/chains", upstream)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.onBusy").value("QUEUE"))
                .andExpect(jsonPath("$.parameterMapping.env").value("params.env"))
                .andReturn();
        String chainId = JsonPath.read(created.getResponse().getContentAsString(), "$.id");

        mvc.perform(get("/api/v1/pipelines/{id}/chains", upstream).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].id").value(chainId));
        mvc.perform(get("/api/v1/pipelines/{id}/chains", upstream).session(observer))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/pipeline-chains/{chainId}", chainId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
        mvc.perform(delete("/api/v1/pipeline-chains/{chainId}", chainId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isNoContent());

        String runPipeline = createPipeline(owner, "chain-events-run");
        String runId = startRun(owner, runPipeline);
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/chain-events", runId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records").isArray());
    }

    @Test
    void chainCyclesAndInvalidMappingsUseStableErrorCodes() throws Exception {
        MockHttpSession owner = signIn();
        String first = createV2Pipeline(owner, "cycle-first");
        String second = createV2Pipeline(owner, "cycle-second");
        mvc.perform(post("/api/v1/pipelines/{id}/chains", first)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"downstreamDefinitionId\":\"" + second + "\"}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/pipelines/{id}/chains", second)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"downstreamDefinitionId\":\"" + first + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PIPELINE_CHAIN_CYCLE"));
        mvc.perform(post("/api/v1/pipelines/{id}/chains", first)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"downstreamDefinitionId\":\"" + first + "\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("PIPELINE_CHAIN_INVALID"));
        mvc.perform(post("/api/v1/pipelines/{id}/chains", first)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"downstreamDefinitionId\":\"" + second
                                + "\",\"onStatus\":\"FAILED\",\"parameterMapping\":{\"missing\":\"params.env\"}}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("PIPELINE_CHAIN_INVALID"));
    }

    private String createV2Pipeline(MockHttpSession session, String name) throws Exception {
        MvcResult created = mvc.perform(post("/api/v1/pipelines")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(v2PipelineBody(name)))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(created.getResponse().getContentAsString(), "$.id");
    }

    private static String v2PipelineBody(String name) {
        return "{\"name\":\"" + name + "\",\"description\":\"\",\"enabled\":true,\"formatVersion\":2,"
                + "\"maxParallelStages\":12,\"maxParallelInstances\":120,\"defaultFailurePolicy\":\"STOP_PIPELINE\","
                + "\"runTimeoutSeconds\":7200,\"parameters\":[{\"name\":\"env\",\"type\":\"STRING\","
                + "\"required\":true,\"enum\":[\"staging\",\"prod\"],\"description\":\"\",\"secret\":false}],"
                + "\"concurrency\":{\"key\":\"deploy-${params.env}\",\"maxActiveRuns\":1,\"maxActiveStages\":8,"
                + "\"onLimit\":\"QUEUE\",\"queueTtlSeconds\":3600,\"priority\":5},\"stages\":["
                + "{\"stageKey\":\"build-app\",\"kind\":\"BUILD\",\"positionIndex\":0,\"configVersion\":1,"
                + "\"config\":{\"buildConfigId\":\"" + buildConfigId + "\"},"
                + "\"failurePolicy\":\"STOP_PIPELINE\",\"runIf\":\"ON_SUCCESS\",\"timeoutSeconds\":600,\"enabled\":true},"
                + "{\"stageKey\":\"package\",\"kind\":\"BUILD\",\"positionIndex\":1,\"configVersion\":1,"
                + "\"config\":{\"buildConfigId\":\"" + buildConfigId + "\"},"
                + "\"failurePolicy\":\"STOP_PIPELINE\",\"runIf\":\"ON_SUCCESS\",\"timeoutSeconds\":600,\"enabled\":true,"
                + "\"dependsOn\":[{\"stageKey\":\"build-app\",\"when\":\"SUCCESS\"}],"
                + "\"when\":\"params.env == 'prod'\"}]}";
    }

    @Test
    void listsRunsAcrossDefinitionsAndMasksIdsForAnObserver() throws Exception {
        MockHttpSession owner = signIn();
        MockHttpSession observer = signIn(OBSERVER, OBSERVER_SECRET);
        String first = createPipeline(owner, "run-list-a");
        String second = createPipeline(owner, "run-list-b");
        startRun(owner, first);
        startRun(owner, second);

        mvc.perform(get("/api/v1/pipeline-runs")
                        .session(owner)
                        .param("current", "1")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].id").isString())
                .andExpect(jsonPath("$.total").isNumber());

        mvc.perform(get("/api/v1/pipeline-runs")
                        .session(owner)
                        .param("definitionId", first)
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.records[0].definitionId").value(first))
                .andExpect(jsonPath("$.records[0].runNo").value(1));

        mvc.perform(get("/api/v1/pipeline-runs")
                        .session(owner)
                        .param("from", String.valueOf(System.currentTimeMillis() + 3_600_000L)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));

        mvc.perform(get("/api/v1/pipeline-runs").session(observer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].id").value(nullValue()))
                .andExpect(jsonPath("$.records[0].definitionId").isString());
    }

    @Test
    void createsPatchesAndDeletesATriggerByResourceId() throws Exception {
        MockHttpSession owner = signIn();
        String pipelineId = createPipeline(owner, "trigger-v2");
        MvcResult created = mvc.perform(post("/api/v1/pipelines/{id}/triggers", pipelineId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"CRON\",\"cronExpression\":\"0 0 * * *\",\"timezone\":\"UTC\","
                                + "\"enabled\":true}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.trigger.kind").value("CRON"))
                .andExpect(jsonPath("$.trigger.updatedAtEpochMillis").isNumber())
                .andReturn();
        String body = created.getResponse().getContentAsString();
        String triggerId = JsonPath.read(body, "$.trigger.id");
        long updatedAt = ((Number) JsonPath.read(body, "$.trigger.updatedAtEpochMillis")).longValue();

        mvc.perform(patch("/api/v1/pipeline-triggers/{triggerId}", triggerId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false,\"expectedUpdatedAtEpochMillis\":" + updatedAt + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));

        // The same version is stale after the first write: the second patch must lose, not clobber.
        mvc.perform(patch("/api/v1/pipeline-triggers/{triggerId}", triggerId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"expectedUpdatedAtEpochMillis\":" + updatedAt + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PIPELINE_TRIGGER_CONFLICT"));

        mvc.perform(post("/api/v1/pipelines/{id}/triggers", pipelineId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"CRON\",\"cronExpression\":\"0 0 * * *\",\"timezone\":\"UTC\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PIPELINE_TRIGGER_CONFLICT"));

        mvc.perform(delete("/api/v1/pipeline-triggers/{triggerId}", triggerId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/pipelines/{id}/triggers", pipelineId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    private String createPipeline(MockHttpSession session, String name) throws Exception {
        MvcResult created = mvc.perform(post("/api/v1/pipelines")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pipelineBody(name)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(name))
                .andExpect(jsonPath("$.stages[0].kind").value("BUILD"))
                .andReturn();
        return JsonPath.read(created.getResponse().getContentAsString(), "$.id");
    }

    private String startRun(MockHttpSession session, String pipelineId) throws Exception {
        return startRun(mvc, session, pipelineId);
    }

    static String startRun(MockMvc mvc, MockHttpSession session, String pipelineId) throws Exception {
        MvcResult accepted = mvc.perform(post("/api/v1/pipelines/{id}/runs", pipelineId)
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"triggerSource\":\"MANUAL\"}"))
                .andExpect(status().isAccepted())
                .andReturn();
        return JsonPath.read(accepted.getResponse().getContentAsString(), "$.id");
    }

    private static String pipelineBody(String name) {
        return "{\"name\":\"" + name + "\",\"description\":\"\",\"enabled\":true,\"stages\":[{"
                + "\"stageKey\":\"build-app\",\"kind\":\"BUILD\",\"positionIndex\":0,\"configVersion\":1,"
                + "\"config\":{\"buildConfigId\":\"" + buildConfigId + "\"},"
                + "\"failurePolicy\":\"STOP\",\"runIf\":\"ON_SUCCESS\",\"timeoutSeconds\":600,\"enabled\":true}]}";
    }

    private MockHttpSession signIn() throws Exception {
        return signIn(ADMIN, ADMIN_SECRET);
    }

    private MockHttpSession signIn(String loginName, String password) {
        return PipelineBoundaryAuth.sessionFor(loginName);
    }
}
