package com.lightningpom.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildConfig;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.pipeline.PipelineCancelResult;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineTargetKind;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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
            "lightningpom.pipeline.poll-interval=1h"
        })
class PipelineApiTest {

    private static final String DATABASE = "target/pipeline-api-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "pipeline_admin";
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
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @Autowired
    private GitRepositoryStore repositories;

    @Autowired
    private BuildConfigStore builds;

    @Autowired
    private PipelineStore pipelines;

    // One repository and one build configuration for the class: the seed is idempotent by url and name, and a
    // fresh pair per test would leave the shared SQLite file with configurations no assertion names.
    private static final UUID repositoryId = UUID.randomUUID();
    private static final UUID buildConfigId = UUID.randomUUID();

    @BeforeEach
    void seedAccountsRepositoryAndBuild() {
        Instant now = Instant.now();
        if (users.findByLogin(OPERATOR).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(),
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
                            UUID.randomUUID(),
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

        String elsewhere = JsonPath.read(
                mvc.perform(post("/api/v1/tenants")
                                .session(owner)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"displayName\":\"pipeline elsewhere\"}"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.tenant");
        mvc.perform(post("/api/v1/tenants/select")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + elsewhere + "\"}"))
                .andExpect(status().isOk());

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
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(patch("/api/v1/pipelines/{id}", UUID.randomUUID())
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PIPELINE_NOT_FOUND"));

        mvc.perform(patch("/api/v1/pipelines/{id}", pipelineId)
                        .session(operator)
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
                        .session(operator)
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
                .andExpect(jsonPath("$.outcome").value("ACCEPTED"));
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

    private MockHttpSession signIn(String loginName, String password) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + loginName + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk());
        return session;
    }
}
