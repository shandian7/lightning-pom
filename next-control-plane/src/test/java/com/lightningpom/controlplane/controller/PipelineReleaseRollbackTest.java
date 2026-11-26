package com.lightningpom.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildConfig;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.BuildRelease;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseFile;
import com.lightningpom.core.build.BuildReleaseFileAction;
import com.lightningpom.core.build.BuildReleaseFileRollbackState;
import com.lightningpom.core.build.BuildReleaseFileStore;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildReleaseStore;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageConfig;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineTargetKind;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * A target-level rollback of a release a pipeline produced.
 *
 * <p>The release domain already tests its own undo door. The question here is the seam: the batch is named by
 * a pipeline stage row, the rollback is a separate operation with its own ledger, and taking one target back
 * must not move the pipeline's verdict, mint a second run, or detach the stage from the batch it recorded.
 * That is the "replay through the pipeline chain" the acceptance list asks for - a rollback an operator runs
 * after a {@code PARTIAL} release, read back through both surfaces.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=rollback_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret",
            "lightningpom.pipeline.poll-interval=1h",
            "lightningpom.pipeline.reconcile-interval=1h"
        })
class PipelineReleaseRollbackTest {

    private static final String DATABASE = "target/pipeline-rollback-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "rollback_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private GitRepositoryStore repositories;

    @Autowired
    private BuildConfigStore builds;

    @Autowired
    private BuildRunStore buildRuns;

    @Autowired
    private BuildReleaseStore releases;

    @Autowired
    private BuildReleaseFileStore releasedFiles;

    @Autowired
    private AgentStore agents;

    @Autowired
    private PipelineStore pipelines;

    private static final AgentId AGENT = AgentId.random();
    private static final UUID BUILD = UUID.randomUUID();
    private static final UUID BATCH = UUID.randomUUID();
    private static final UUID TARGET = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();

    @BeforeEach
    void seedTheReleaseChain() {
        Instant now = Instant.now();
        if (agents.findById(TenantId.STANDALONE, AGENT).isEmpty()) {
            agents.save(new AgentRecord(
                    AGENT, TenantId.STANDALONE, "rollback-runner", "302a0607", "1.0.0", now, now, null));
        }
        UUID repositoryId = UUID.randomUUID();
        if (repositories
                .findByUrl(TenantId.STANDALONE, "https://git.example.com/rollback/widget.git")
                .isEmpty()) {
            repositories.create(new GitRepository(
                    repositoryId,
                    TenantId.STANDALONE,
                    "https://git.example.com/rollback/widget.git",
                    "ops",
                    new SealedSecret("sealed", 1),
                    ADMIN,
                    now));
        }
        if (builds.find(TenantId.STANDALONE, BUILD).isEmpty()) {
            builds.create(new BuildConfig(
                    BUILD,
                    TenantId.STANDALONE,
                    "rollback-app",
                    repositories
                            .findByUrl(TenantId.STANDALONE, "https://git.example.com/rollback/widget.git")
                            .orElseThrow()
                            .id(),
                    "main",
                    "mvn -B package",
                    List.of("target/app.jar"),
                    14,
                    now,
                    ADMIN,
                    now,
                    ADMIN));
        }
        if (buildRuns.find(TenantId.STANDALONE, RUN).isEmpty()) {
            buildRuns.createQueued(TenantId.STANDALONE, RUN, BUILD, AGENT, ADMIN, now);
            buildRuns.markRunning(TenantId.STANDALONE, RUN, now);
            buildRuns.finish(
                    TenantId.STANDALONE,
                    RUN,
                    BuildRunStatus.SUCCEEDED,
                    0,
                    null,
                    "0123456789abcdef0123456789abcdef01234567",
                    false,
                    now);
        }
        // The batch a pipeline RELEASE stage would have recorded: one target landed, one did not, so the
        // stage it belongs to is PARTIAL and the platform has something an operator can take back.
        if (releases.findBatch(TenantId.STANDALONE, BATCH).isEmpty()) {
            BuildRelease target = new BuildRelease(
                    TARGET,
                    BATCH,
                    TenantId.STANDALONE,
                    BUILD,
                    RUN,
                    BuildReleaseStatus.RUNNING,
                    AGENT,
                    "files",
                    "apps/widget",
                    false,
                    null,
                    null,
                    ADMIN,
                    now,
                    now,
                    null,
                    0,
                    0,
                    null,
                    null);
            releases.createRunning(
                    new BuildReleaseBatch(
                            BATCH,
                            TenantId.STANDALONE,
                            BUILD,
                            RUN,
                            BuildReleaseBatchStatus.RUNNING,
                            1,
                            0,
                            0,
                            null,
                            null,
                            ADMIN,
                            now,
                            null,
                            0,
                            0,
                            null,
                            null),
                    List.of(target));
            releases.finishTarget(TenantId.STANDALONE, TARGET, BuildReleaseStatus.SUCCEEDED, 1, 9, null, null, now);
            releases.finishBatch(
                    TenantId.STANDALONE, BATCH, BuildReleaseBatchStatus.SUCCEEDED, 1, 0, 1, 9, null, null, now);
            // A created file is the one shape whose undo needs no backup on disk: the rollback deletes it.
            // Without a captured row the rollback door refuses the request, which is its own test elsewhere.
            releasedFiles.capture(new BuildReleaseFile(
                    UUID.randomUUID(),
                    TenantId.STANDALONE,
                    BATCH,
                    TARGET,
                    "apps/widget/app.jar",
                    BuildReleaseFileAction.CREATED,
                    null,
                    0,
                    null,
                    BuildReleaseFileRollbackState.PENDING,
                    now,
                    null));
        }
    }

    @Test
    void aTargetRollbackLeavesThePipelineLedgerUntouched() throws Exception {
        MockHttpSession owner = signIn();
        String pipelineId = createPipeline(owner);
        String runId = startRun(owner, pipelineId);
        UUID runUuid = UUID.fromString(runId);

        // The stage the executor would have written: RELEASE over the seeded batch, ended PARTIAL because the
        // pipeline's own view of a landed target is "some of the fan-out succeeded".
        assertTrue(pipelines.claimRun(
                TenantId.STANDALONE.value(), runUuid, 0, "test", Instant.now().plusSeconds(90), Instant.now()));
        PipelineStageRun stage = releaseStage(runUuid);
        pipelines.createStage(stage, 1);
        pipelines.startStage(
                TenantId.STANDALONE.value(),
                stage.id(),
                1,
                Instant.now(),
                Instant.now().plusSeconds(600));
        assertTrue(pipelines.linkStage(
                TenantId.STANDALONE.value(), stage.id(), 1, null, BATCH, null, null, null, null, null, Instant.now()));
        pipelines.finishStage(
                TenantId.STANDALONE.value(),
                runUuid,
                stage.id(),
                1,
                PipelineStageStatus.PARTIAL,
                null,
                null,
                null,
                Instant.now());
        pipelines.finishRun(
                TenantId.STANDALONE.value(), runUuid, 1, PipelineRunStatus.PARTIAL, null, null, Instant.now());

        mvc.perform(post("/api/v1/build-releases/{id}/rollback", BATCH)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetIds\":[\"" + TARGET + "\"],\"confirm\":\"" + TARGET + "\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.batchId").value(BATCH.toString()))
                .andExpect(jsonPath("$.targetCount").value(1));

        mvc.perform(get("/api/v1/build-releases/{id}/rollbacks", BATCH).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].batchId").value(BATCH.toString()));

        // The pipeline ledger still reads what the run recorded: the same verdict, the same batch, one run.
        mvc.perform(get("/api/v1/pipeline-runs/{runId}", runId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PARTIAL"));
        mvc.perform(get("/api/v1/pipeline-runs/{runId}/stages", runId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].releaseBatchId").value(BATCH.toString()))
                .andExpect(jsonPath("$[0].status").value("PARTIAL"));
        mvc.perform(get("/api/v1/pipelines/{id}/runs", pipelineId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(1))
                .andExpect(jsonPath("$.records[0].runNo").value(1));
    }

    private PipelineStageRun releaseStage(UUID runId) {
        PipelineStageConfig config = PipelineStageConfig.release(
                "build-app",
                List.of(new PipelineReleaseTargetConfig(AGENT.value(), "files", "apps/widget", false, null)),
                null,
                null);
        return new PipelineStageRun(
                UUID.randomUUID(),
                TenantId.STANDALONE.value(),
                runId,
                null,
                "release-app",
                1,
                "files",
                PipelineTargetKind.AGENT,
                AGENT.value(),
                PipelineStageStatus.QUEUED,
                1,
                PipelineJson.writeConfig(config),
                "{}",
                null,
                null,
                BATCH,
                null,
                null,
                null,
                AGENT.value(),
                1,
                0,
                0,
                false,
                1,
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
                Instant.now(),
                Instant.now());
    }

    private String createPipeline(MockHttpSession session) throws Exception {
        String body = "{\"name\":\"rollback-pipeline\",\"description\":\"\",\"enabled\":true,\"stages\":["
                + "{\"stageKey\":\"build-app\",\"kind\":\"BUILD\",\"positionIndex\":0,\"configVersion\":1,"
                + "\"config\":{\"buildConfigId\":\"" + BUILD + "\"},\"failurePolicy\":\"STOP\","
                + "\"runIf\":\"ON_SUCCESS\",\"timeoutSeconds\":600,\"enabled\":true},"
                + "{\"stageKey\":\"release-app\",\"kind\":\"RELEASE\",\"positionIndex\":1,\"configVersion\":1,"
                + "\"config\":{\"upstreamStageKey\":\"build-app\",\"targets\":[{\"agentId\":\"" + AGENT
                + "\",\"rootId\":\"files\",\"path\":\"apps/widget\",\"replaceExisting\":false}]},"
                + "\"failurePolicy\":\"STOP\",\"runIf\":\"ON_SUCCESS\",\"timeoutSeconds\":3600,\"enabled\":true}]}";
        MvcResult created = mvc.perform(post("/api/v1/pipelines")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(created.getResponse().getContentAsString(), "$.id");
    }

    private String startRun(MockHttpSession session, String pipelineId) throws Exception {
        MvcResult accepted = mvc.perform(post("/api/v1/pipelines/{id}/runs", pipelineId)
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"triggerSource\":\"MANUAL\"}"))
                .andExpect(status().isAccepted())
                .andReturn();
        return JsonPath.read(accepted.getResponse().getContentAsString(), "$.id");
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
}
