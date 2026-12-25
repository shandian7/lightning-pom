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
package com.lightningpom.pipeline.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.pipeline.LogCursorInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelNotAllowedException;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelOutcome;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevision;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineDisabledException;
import com.lightningpom.pipeline.core.pipeline.PipelineDraft;
import com.lightningpom.pipeline.core.pipeline.PipelineGraphValidator;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineNameTakenException;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunCreation;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineRunPage;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 定义生命周期、触发幂等、取消矩阵与重跑快照的用例规则。 */
class PipelineUseCasesTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-25T10:00:00Z");
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));
    private static final UUID BUILD = UUID.randomUUID();
    private static final UUID CHANNEL = UUID.randomUUID();

    @Test
    void createAndCopyWriteDifferentAuditVerbsAndFreshDefinitionIdentity() {
        Store store = new Store();
        RecordingAudit audit = new RecordingAudit();
        ManagePipelinesUseCase manage = manage(store, audit);

        PipelineDefinition created = manage.create(OWNER, TENANT, draft("release", buildStage()), NOW);
        PipelineDefinition copied = manage.copy(OWNER, TENANT, created.id(), "release-copy", NOW.plusSeconds(1));

        assertEquals(List.of("pipeline.create", "pipeline.copy"), audit.actions());
        assertEquals(1, copied.definitionVersion());
        assertEquals(1, copied.nextRunNo());
        assertNotEquals(created.id(), copied.id());
        assertNotEquals(
                created.stages().getFirst().id(), copied.stages().getFirst().id());
        assertEquals("release-copy", copied.name());
    }

    @Test
    void definitionRevisionsAreImmutableAndRestoreCreatesANewVersion() {
        Store store = new Store();
        RecordingAudit audit = new RecordingAudit();
        InMemoryRevisions revisions = new InMemoryRevisions();
        ManagePipelinesUseCase manage = new ManagePipelinesUseCase(
                store.proxy(),
                store.proxy(),
                validator(),
                new PipelineGraphValidator(validator(), store.proxy(), PipelineFeatures.disabled()),
                audit,
                NoTransactionUnitOfWork.INSTANCE,
                PipelineFeatures.disabled(),
                revisions);
        PipelineDefinition created = manage.create(OWNER, TENANT, draft("revision", buildStage()), NOW);
        manage.update(OWNER, TENANT, created.id(), draft("revision-2", buildStage()), NOW.plusSeconds(1));

        assertEquals(
                2,
                manage.revisions(OWNER, TENANT, created.id(), null, PageRequest.of(1, 10))
                        .total());
        assertEquals(1, manage.revision(OWNER, TENANT, created.id(), 1).version());
        PipelineDefinition restored = manage.restore(
                OWNER,
                TENANT,
                created.id(),
                PipelineDefinitionSnapshot.ofAll(created),
                null,
                "rollback",
                NOW.plusSeconds(2));
        assertEquals(3, restored.definitionVersion());
        assertEquals("revision", restored.name());
        assertEquals("rollback", manage.revision(OWNER, TENANT, created.id(), 3).changeSummary());
        assertEquals(ManagePipelinesUseCase.RESTORE, audit.actions().getLast());
        assertEquals(
                2,
                manage.revisions(OWNER, TENANT, created.id(), 3L, PageRequest.of(1, 10))
                        .total());
    }

    @Test
    void dryRunAndSubPipelineStartsFreezeTheirExecutionMetadata() {
        Store store = new Store();
        RunPipelineUseCase runs = runsV2(store);
        PipelineDefinitionOptions options = new PipelineDefinitionOptions(
                2,
                8,
                100,
                PipelineFailurePolicy.STOP_PIPELINE,
                86400,
                List.of(new PipelineParameter("env", PipelineParameter.Type.STRING, true, null, List.of(), "", false)),
                null);
        PipelineDefinition child = manageV2(store, new RecordingAudit())
                .create(
                        OWNER,
                        TENANT,
                        new PipelineDraft("child", "", true, List.of(v2BuildStage("build", 0, List.of())), options),
                        NOW);
        UUID parentRun = UUID.randomUUID();
        UUID parentStage = UUID.randomUUID();
        PipelineRun subRun = runs.startSubPipeline(
                        TENANT,
                        child.id(),
                        PipelineDefinitionSnapshot.ofAll(child),
                        PipelineJson.writeSnapshot(PipelineDefinitionSnapshot.ofAll(child)),
                        Map.of("env", "prod"),
                        5,
                        "sub-key",
                        "owner",
                        parentRun,
                        UUID.randomUUID(),
                        parentStage,
                        1,
                        0,
                        NOW)
                .run();
        assertEquals(parentRun, subRun.execution().parentRunId());
        assertEquals(parentStage, subRun.execution().parentStageRunId());
        assertEquals(1, subRun.execution().callDepth());
        assertEquals(1, subRun.execution().definitionRevision());
        assertTrue(subRun.execution().parametersJson().contains("\"env\":\"prod\""));

        PipelineDefinition dry = manageV2(store, new RecordingAudit())
                .create(OWNER, TENANT, v2Draft("dry", v2BuildStage("build", 0, List.of())), NOW);
        PipelineRun dryRun = runs.startDryRun(OWNER, TENANT, dry.id(), Map.of(), 5, "dry-key", NOW)
                .run();
        assertEquals(
                com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode.DRY_RUN,
                dryRun.execution().executionMode());
        assertTrue(dryRun.definitionSnapshotJson().contains("\"executionMode\":\"DRY_RUN\""));
        PipelineDefinition automatic = manageV2(store, new RecordingAudit())
                .create(OWNER, TENANT, v2Draft("automatic-dry", v2BuildStage("build", 0, List.of())), NOW);
        PipelineRun automaticRun = runs.startAutomatic(
                        TENANT, automatic.id(), PipelineTriggerSource.CRON, "cron", "cron-key", true, NOW)
                .run();
        assertEquals(
                com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode.DRY_RUN,
                automaticRun.execution().executionMode());
    }

    @Test
    void observerReadsTheListButCannotViewOrWriteDefinitions() {
        Store store = new Store();
        RecordingAudit audit = new RecordingAudit();
        ManagePipelinesUseCase manage = manage(store, audit);
        manage.create(OWNER, TENANT, draft("release", buildStage()), NOW);

        assertEquals(
                1,
                manage.list(OBSERVER, TENANT, null, null, PageRequest.of(1, 10))
                        .records()
                        .size());
        assertThrows(
                AuthorizationException.class,
                () -> manage.view(
                        OBSERVER,
                        TENANT,
                        store.definitions.values().iterator().next().id()));
        assertThrows(
                AuthorizationException.class, () -> manage.create(OBSERVER, TENANT, draft("other", buildStage()), NOW));
        assertEquals(1, audit.events.size());
    }

    @Test
    void activeRunAllowsOnlyMetadataEdits() {
        Store store = new Store();
        ManagePipelinesUseCase manage = manage(store, new RecordingAudit());
        PipelineDefinition created = manage.create(OWNER, TENANT, draft("release", buildStage()), NOW);
        runs(store).start(OWNER, TENANT, created.id(), null, NOW);

        PipelineDefinition renamed =
                manage.update(OWNER, TENANT, created.id(), draft("renamed", buildStage()), NOW.plusSeconds(1));
        assertEquals(2, renamed.definitionVersion());
        assertEquals("renamed", renamed.name());
        assertThrows(
                PipelineConflictException.class,
                () -> manage.update(
                        OWNER,
                        TENANT,
                        created.id(),
                        draft("renamed", buildStage(UUID.randomUUID())),
                        NOW.plusSeconds(2)));
    }

    @Test
    void triggerIsIdempotentAndAnActiveConflictRollsBackItsRunNumber() {
        Store store = new Store();
        RecordingAudit audit = new RecordingAudit();
        ManagePipelinesUseCase manage = manage(store, audit);
        RunPipelineUseCase run = runs(store);
        PipelineDefinition definition = manage.create(OWNER, TENANT, draft("release", buildStage()), NOW);

        PipelineStartResult first = run.start(OWNER, TENANT, definition.id(), "request-1", NOW);
        PipelineStartResult replay = run.start(OWNER, TENANT, definition.id(), "request-1", NOW.plusSeconds(1));
        assertTrue(replay.replayed());
        assertEquals(first.run().id(), replay.run().id());
        PipelineConflictException conflict = assertThrows(
                PipelineConflictException.class,
                () -> run.start(OWNER, TENANT, definition.id(), "request-2", NOW.plusSeconds(2)));
        assertEquals(first.run().id(), conflict.activeRunId());
        assertEquals(1, audit.actions().size());

        store.finish(first.run(), PipelineRunStatus.CANCELLED, NOW.plusSeconds(3));
        PipelineStartResult next = run.start(OWNER, TENANT, definition.id(), "request-3", NOW.plusSeconds(4));
        assertEquals(2, next.run().runNo());
    }

    @Test
    void defaultRerunUsesTheOriginalSnapshotAfterTheDefinitionIsSoftDeleted() {
        Store store = new Store();
        ManagePipelinesUseCase manage = manage(store, new RecordingAudit());
        RunPipelineUseCase run = runs(store);
        PipelineDefinition definition = manage.create(OWNER, TENANT, draft("release", buildStage()), NOW);
        PipelineRun original =
                run.start(OWNER, TENANT, definition.id(), null, NOW).run();
        store.finish(original, PipelineRunStatus.FAILED, NOW.plusSeconds(1));
        manage.delete(OWNER, TENANT, definition.id(), NOW.plusSeconds(2));

        PipelineStartResult rerun = run.rerun(
                OWNER,
                TENANT,
                original.id(),
                false,
                PipelineDefinitionSnapshot.of(definition),
                original.definitionSnapshotJson(),
                null,
                NOW.plusSeconds(3));

        assertEquals(original.id(), rerun.run().rerunOf());
        assertEquals(original.definitionSnapshotJson(), rerun.run().definitionSnapshotJson());
        assertEquals(2, rerun.run().runNo());
        assertThrows(PipelineNotFoundException.class, () -> manage.view(OWNER, TENANT, definition.id()));
        assertThrows(
                PipelineNotFoundException.class,
                () -> run.rerun(OWNER, TENANT, original.id(), true, null, null, null, NOW.plusSeconds(4)));
    }

    @Test
    void cancellationIsIdempotentAndTerminalMatrixDoesNotRewriteSuccess() {
        Store store = new Store();
        ManagePipelinesUseCase manage = manage(store, new RecordingAudit());
        RunPipelineUseCase run = runs(store);
        PipelineDefinition definition = manage.create(OWNER, TENANT, draft("release", buildStage()), NOW);
        PipelineRun active =
                run.start(OWNER, TENANT, definition.id(), null, NOW).run();

        var accepted = run.cancel(OWNER, TENANT, active.id(), NOW.plusSeconds(1));
        var repeated = run.cancel(OWNER, TENANT, active.id(), NOW.plusSeconds(2));
        assertEquals(PipelineCancelOutcome.ACCEPTED, accepted.outcome());
        assertEquals(PipelineCancelOutcome.CANCELLING, repeated.outcome());
        assertEquals(accepted.cancelRequestedAt(), repeated.cancelRequestedAt());

        store.finish(active, PipelineRunStatus.CANCELLED, NOW.plusSeconds(3));
        assertEquals(
                PipelineCancelOutcome.ALREADY_TERMINAL,
                run.cancel(OWNER, TENANT, active.id(), NOW.plusSeconds(4)).outcome());

        PipelineDefinition other = manage.create(OWNER, TENANT, draft("other", buildStage()), NOW);
        PipelineRun succeeded = run.start(OWNER, TENANT, other.id(), null, NOW).run();
        store.finish(succeeded, PipelineRunStatus.SUCCEEDED, NOW.plusSeconds(5));
        assertThrows(
                PipelineCancelNotAllowedException.class,
                () -> run.cancel(OWNER, TENANT, succeeded.id(), NOW.plusSeconds(6)));
    }

    @Test
    void aFailureAfterCancelRequestStillRefusesRepeatedCancellation() {
        Store store = new Store();
        ManagePipelinesUseCase manage = manage(store, new RecordingAudit());
        RunPipelineUseCase run = runs(store);
        PipelineDefinition definition = manage.create(OWNER, TENANT, draft("release", buildStage()), NOW);
        PipelineRun active =
                run.start(OWNER, TENANT, definition.id(), null, NOW).run();
        run.cancel(OWNER, TENANT, active.id(), NOW.plusSeconds(1));
        store.finish(active, PipelineRunStatus.FAILED, NOW.plusSeconds(2));

        assertThrows(
                PipelineCancelNotAllowedException.class,
                () -> run.cancel(OWNER, TENANT, active.id(), NOW.plusSeconds(3)));
    }

    @Test
    void notifyDefaultsToAlwaysAndDisabledDefinitionsCannotStart() {
        Store store = new Store();
        ManagePipelinesUseCase manage = manage(store, new RecordingAudit());
        RunPipelineUseCase run = runs(store);
        PipelineDefinition definition =
                manage.create(OWNER, TENANT, draft("release", buildStage(), notifyStage(null)), NOW);
        assertEquals(PipelineRunIf.ALWAYS, definition.stages().get(1).runIf());

        manage.setEnabled(OWNER, TENANT, definition.id(), false, NOW.plusSeconds(1));
        assertThrows(
                PipelineDisabledException.class,
                () -> run.start(OWNER, TENANT, definition.id(), null, NOW.plusSeconds(2)));
    }

    @Test
    void detailReadsEnforceTenantAndLogCursorBounds() {
        Store store = new Store();
        ManagePipelinesUseCase manage = manage(store, new RecordingAudit());
        RunPipelineUseCase run = runs(store);
        ViewPipelineUseCase view = new ViewPipelineUseCase(store.proxy(), store.proxy(), store.proxy(), store.proxy());
        PipelineDefinition definition = manage.create(OWNER, TENANT, draft("release", buildStage()), NOW);
        PipelineRun active =
                run.start(OWNER, TENANT, definition.id(), null, NOW).run();
        PipelineStageRun stage = new PipelineStageRun(
                UUID.randomUUID(),
                TENANT.value(),
                active.id(),
                null,
                "build-app",
                1,
                "",
                null,
                null,
                PipelineStageStatus.RUNNING,
                1,
                "{}",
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
                NOW,
                null,
                NOW,
                NOW);
        store.stages.put(stage.id(), stage);

        TenantId elsewhere = new TenantId(UUID.randomUUID());
        Principal foreign = new Principal("foreign", elsewhere, Set.of(Role.OWNER));
        assertThrows(PipelineNotFoundException.class, () -> view.run(foreign, elsewhere, active.id()));
        assertThrows(LogCursorInvalidException.class, () -> view.logs(OWNER, TENANT, active.id(), stage.id(), 2, 100));
    }

    @Test
    void deletedNamesStayReservedWithinTheTenant() {
        Store store = new Store();
        ManagePipelinesUseCase manage = manage(store, new RecordingAudit());
        PipelineDefinition definition = manage.create(OWNER, TENANT, draft("release", buildStage()), NOW);
        manage.delete(OWNER, TENANT, definition.id(), NOW.plusSeconds(1));

        assertThrows(
                PipelineNameTakenException.class,
                () -> manage.create(OWNER, TENANT, draft("release", buildStage()), NOW.plusSeconds(2)));
    }

    @Test
    void v2WritesAreClosedByDefaultAndExecutionStaysClosedInTheContractSlice() {
        Store store = new Store();
        RecordingAudit audit = new RecordingAudit();
        ManagePipelinesUseCase manage = manage(store, audit);
        PipelineDraft graph = v2Draft("graph", v2BuildStage("build", 0, List.of()));

        assertThrows(PipelineDagDisabledException.class, () -> manage.create(OWNER, TENANT, graph, NOW));

        ManagePipelinesUseCase enabled = manageV2(store, audit);
        PipelineDefinition created = enabled.create(OWNER, TENANT, graph, NOW);
        assertEquals(2, created.options().formatVersion());
        assertThrows(
                PipelineDagDisabledException.class, () -> runs(store).start(OWNER, TENANT, created.id(), null, NOW));
    }

    @Test
    void v2CopyValidationAndUpgradePreserveTheDeclarativeGraph() {
        Store store = new Store();
        RecordingAudit audit = new RecordingAudit();
        ManagePipelinesUseCase v1 = manage(store, audit);
        PipelineDefinition source = v1.create(OWNER, TENANT, draft("linear", buildStage()), NOW);
        ManagePipelinesUseCase v2 = manageV2(store, audit);

        PipelineDraft upgraded = v2.upgradeFormat(OWNER, TENANT, source.id(), 2, NOW.plusSeconds(1));
        assertEquals(2, upgraded.options().formatVersion());
        assertEquals(
                PipelineFailurePolicy.STOP_PIPELINE,
                upgraded.stages().getFirst().failurePolicy());
        assertTrue(v2.validate(OWNER, TENANT, source.id(), upgraded, NOW.plusSeconds(2))
                .valid());

        PipelineDefinition created = v2.create(
                OWNER,
                TENANT,
                v2Draft(
                        "diamond",
                        v2BuildStage("build-a", 0, List.of()),
                        v2BuildStage("build-b", 1, List.of()),
                        v2BuildStage("release", 2, List.of("build-a", "build-b"))),
                NOW.plusSeconds(3));
        PipelineDefinition copied = v2.copy(OWNER, TENANT, created.id(), "diamond-copy", NOW.plusSeconds(4));

        assertEquals(created.options(), copied.options());
        assertEquals(created.stages().get(2).dependsOn(), copied.stages().get(2).dependsOn());
        assertEquals(
                List.of(
                        "pipeline.create",
                        "pipeline.graph.upgrade",
                        "pipeline.validate",
                        "pipeline.create",
                        "pipeline.copy"),
                audit.actions());
    }

    private static ManagePipelinesUseCase manageV2(Store store, RecordingAudit audit) {
        PipelineValidator validator = validator();
        PipelineFeatures features =
                new PipelineFeatures(true, true, false, true, false, false, false, false, false, false, false);
        return new ManagePipelinesUseCase(
                store.proxy(),
                store.proxy(),
                validator,
                new PipelineGraphValidator(validator, store.proxy(), features),
                audit,
                NoTransactionUnitOfWork.INSTANCE,
                features);
    }

    private static PipelineDraft v2Draft(String name, PipelineDraft.Stage... stages) {
        return new PipelineDraft(name, "", true, List.of(stages), PipelineDefinitionOptions.v2Defaults());
    }

    private static PipelineDraft.Stage v2BuildStage(String key, int position, List<String> dependencies) {
        return new PipelineDraft.Stage(
                key,
                PipelineStageKind.BUILD,
                position,
                1,
                PipelineStageConfig.build(BUILD),
                PipelineJson.writeConfig(PipelineStageConfig.build(BUILD)),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                dependencies.stream()
                        .map(dependencyKey -> new PipelineDependency(dependencyKey, "SUCCESS"))
                        .toList(),
                dependencies.size() > 1
                        ? new PipelineStageOrchestration(
                                null, PipelineJoin.all(), null, null, null, null, List.of(), null, null)
                        : PipelineStageOrchestration.empty());
    }

    private static ManagePipelinesUseCase manage(Store store, RecordingAudit audit) {
        return new ManagePipelinesUseCase(
                store.proxy(), store.proxy(), validator(), audit, NoTransactionUnitOfWork.INSTANCE);
    }

    private static RunPipelineUseCase runsV2(Store store) {
        PipelineFeatures features =
                new PipelineFeatures(true, true, false, true, false, false, true, false, false, false, false);
        return new RunPipelineUseCase(RunPipelineDeps.minimal(
                        store.proxy(),
                        store.proxy(),
                        store.proxy(),
                        validator(),
                        new RecordingAudit(),
                        NoTransactionUnitOfWork.INSTANCE,
                        Duration.ofSeconds(60),
                        Duration.ofSeconds(60))
                .withFeatures(features));
    }

    private static RunPipelineUseCase runs(Store store) {
        return new RunPipelineUseCase(RunPipelineDeps.minimal(
                store.proxy(),
                store.proxy(),
                store.proxy(),
                validator(),
                new RecordingAudit(),
                NoTransactionUnitOfWork.INSTANCE,
                Duration.ofSeconds(60),
                Duration.ofSeconds(60)));
    }

    private static PipelineValidator validator() {
        BuildConfig config = new BuildConfig(
                BUILD,
                TENANT,
                "app",
                UUID.randomUUID(),
                "main",
                "mvn package",
                List.of("target/app.jar"),
                14,
                NOW,
                "owner",
                NOW,
                "owner");
        GitRepository repository = new GitRepository(
                UUID.randomUUID(),
                TENANT,
                "https://example.test/repo.git",
                "owner",
                new SealedSecret("ciphertext", 1),
                "owner",
                NOW);
        return new PipelineValidator(
                returning(BuildConfigStore.class, Optional.of(config)),
                returning(GitRepositoryStore.class, Optional.of(repository)),
                null,
                returning(AlertChannelStore.class, Optional.of(new Object())),
                null,
                null);
    }

    private static <T> T returning(Class<T> type, Object value) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            if (method.getName().equals("find")) {
                return value;
            }
            throw new UnsupportedOperationException(method.getName());
        }));
    }

    private static PipelineDraft draft(String name, PipelineDraft.Stage... stages) {
        return new PipelineDraft(name, "", true, List.of(stages));
    }

    private static PipelineDraft.Stage buildStage() {
        return buildStage(BUILD);
    }

    private static PipelineDraft.Stage buildStage(UUID configId) {
        return stage(
                "build-app",
                PipelineStageKind.BUILD,
                0,
                PipelineStageConfig.build(configId),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                60,
                true);
    }

    private static PipelineDraft.Stage notifyStage(PipelineRunIf runIf) {
        return stage(
                "notify",
                PipelineStageKind.NOTIFY,
                1,
                PipelineStageConfig.notify(CHANNEL, "PIPELINE_RUN_RESULT", Map.of()),
                PipelineFailurePolicy.STOP,
                runIf,
                60,
                true);
    }

    private static PipelineDraft.Stage stage(
            String key,
            PipelineStageKind kind,
            int position,
            PipelineStageConfig config,
            PipelineFailurePolicy failurePolicy,
            PipelineRunIf runIf,
            int timeout,
            boolean enabled) {
        return new PipelineDraft.Stage(
                key,
                kind,
                position,
                1,
                config,
                PipelineJson.writeConfig(config),
                failurePolicy,
                runIf,
                timeout,
                enabled,
                null);
    }

    private static final class InMemoryRevisions implements PipelineDefinitionRevisionStore {
        private final List<PipelineDefinitionRevision> rows = new ArrayList<>();

        @Override
        public Optional<PipelineDefinitionRevision> find(UUID tenantId, UUID definitionId, int version) {
            return rows.stream()
                    .filter(row -> row.tenantId().equals(tenantId)
                            && row.definitionId().equals(definitionId)
                            && row.version() == version)
                    .findFirst();
        }

        @Override
        public List<PipelineDefinitionRevision> revisions(
                UUID tenantId, UUID definitionId, Long beforeVersion, int limit, long offset) {
            return rows.stream()
                    .filter(row -> row.tenantId().equals(tenantId)
                            && row.definitionId().equals(definitionId)
                            && (beforeVersion == null || row.version() < beforeVersion))
                    .sorted(Comparator.comparingInt(PipelineDefinitionRevision::version)
                            .reversed())
                    .skip(offset)
                    .limit(limit)
                    .toList();
        }

        @Override
        public int count(UUID tenantId, UUID definitionId, Long beforeVersion) {
            return (int) rows.stream()
                    .filter(row -> row.tenantId().equals(tenantId)
                            && row.definitionId().equals(definitionId)
                            && (beforeVersion == null || row.version() < beforeVersion))
                    .count();
        }

        @Override
        public void create(PipelineDefinitionRevision revision) {
            rows.add(revision);
        }

        @Override
        public int deleteOlderThan(UUID tenantId, UUID definitionId, Instant before) {
            return (int) rows.stream()
                    .filter(row -> row.tenantId().equals(tenantId)
                            && row.definitionId().equals(definitionId)
                            && row.createdAt().isBefore(before))
                    .count();
        }

        @Override
        public int deleteExcess(UUID tenantId, UUID definitionId, int keepLatest) {
            return 0;
        }
    }

    private static final class Store implements InvocationHandler {

        private final Map<UUID, PipelineDefinition> definitions = new HashMap<>();
        private final Map<UUID, PipelineRun> runs = new HashMap<>();
        private final Map<UUID, PipelineStageRun> stages = new HashMap<>();
        private final PipelineStore proxy = proxy();

        private PipelineStore proxy() {
            return (PipelineStore) Proxy.newProxyInstance(
                    PipelineStore.class.getClassLoader(), new Class<?>[] {PipelineStore.class}, this);
        }

        private void finish(PipelineRun run, PipelineRunStatus status, Instant at) {
            runs.put(run.id(), withStatus(run, status, null, null, at));
        }

        private List<PipelineDefinition> matchingDefinitions(Object[] args) {
            return definitions.values().stream()
                    .filter(row -> row.tenantId().equals(args[0]) && row.deletedAt() == null)
                    .filter(row -> args[1] == null || row.name().contains((String) args[1]))
                    .filter(row -> args[2] == null || row.enabled() == (Boolean) args[2])
                    .filter(row -> args[3] == null || row.options().formatVersion() == (Integer) args[3])
                    .toList();
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "findDefinition" -> findDefinition((UUID) args[0], (UUID) args[1], false);
                case "findDefinitionIncludingDeleted" -> findDefinition((UUID) args[0], (UUID) args[1], true);
                case "findDefinitionByName" ->
                    definitions.values().stream()
                            .filter(row ->
                                    row.tenantId().equals(args[0]) && row.name().equals(args[1]))
                            .findFirst();
                case "definitions" ->
                    matchingDefinitions(args).stream()
                            .sorted(Comparator.comparing(PipelineDefinition::createdAt))
                            .skip((long) args[5])
                            .limit((int) args[4])
                            .toList();
                case "countDefinitions" -> matchingDefinitions(args).size();
                case "createDefinition" -> {
                    createDefinition((PipelineDefinition) args[0]);
                    yield null;
                }
                case "updateDefinition" -> {
                    definitions.put(((PipelineDefinition) args[0]).id(), (PipelineDefinition) args[0]);
                    yield true;
                }
                case "setDefinitionEnabled" -> setEnabled((UUID) args[0], (UUID) args[1], (boolean) args[2]);
                case "softDeleteDefinition" -> softDelete((UUID) args[0], (UUID) args[1], (Instant) args[2]);
                case "activeRun" ->
                    runs.values().stream()
                            .filter(row -> row.tenantId().equals(args[0])
                                    && row.definitionId().equals(args[1])
                                    && !row.isTerminal())
                            .findFirst();
                case "createRun" -> createRun((PipelineDefinition) args[0], (PipelineRun) args[1]);
                case "findRun" ->
                    Optional.ofNullable(runs.get(args[1]))
                            .filter(row -> row.tenantId().equals(args[0]));
                case "findRunByIdempotency" ->
                    runs.values().stream()
                            .filter(row -> row.tenantId().equals(args[0])
                                    && row.definitionId().equals(args[1])
                                    && args[2].equals(row.idempotencyKey()))
                            .findFirst();
                case "runHistory" -> history((UUID) args[0], (UUID) args[1], (Long) args[2], (int) args[3]);
                case "finishRun" ->
                    finishRun(
                            (UUID) args[0],
                            (UUID) args[1],
                            (long) args[2],
                            (PipelineRunStatus) args[3],
                            (String) args[4],
                            (String) args[5],
                            (Instant) args[6]);
                case "stages" ->
                    stages.values().stream()
                            .filter(row -> row.tenantId().equals(args[0])
                                    && row.runId().equals(args[1]))
                            .sorted(Comparator.comparing(PipelineStageRun::createdAt)
                                    .thenComparing(PipelineStageRun::id))
                            .toList();
                case "findStage" ->
                    Optional.ofNullable(stages.get(args[1]))
                            .filter(row -> row.tenantId().equals(args[0]));
                case "requestRunCancel" ->
                    requestCancel((UUID) args[0], (UUID) args[1], (Instant) args[2], (Instant) args[3]);
                case "requestStageCancel" ->
                    requestStageCancel((UUID) args[0], (UUID) args[1], (String) args[2], (Instant) args[3]);
                case "logs" -> List.of();
                case "artifact" -> Optional.empty();
                default -> throw new UnsupportedOperationException(method.getName());
            };
        }

        private Optional<PipelineDefinition> findDefinition(UUID tenantId, UUID id, boolean includeDeleted) {
            return Optional.ofNullable(definitions.get(id))
                    .filter(row -> row.tenantId().equals(tenantId))
                    .filter(row -> includeDeleted || row.deletedAt() == null);
        }

        private void createDefinition(PipelineDefinition definition) {
            if (definitions.values().stream()
                    .anyMatch(row -> row.tenantId().equals(definition.tenantId())
                            && row.name().equals(definition.name()))) {
                throw new PipelineNameTakenException("pipeline name is already used");
            }
            definitions.put(definition.id(), definition);
        }

        private boolean setEnabled(UUID tenantId, UUID id, boolean enabled) {
            PipelineDefinition found = findDefinition(tenantId, id, false).orElseThrow();
            definitions.put(
                    id,
                    new PipelineDefinition(
                            found.id(),
                            found.tenantId(),
                            found.name(),
                            found.description(),
                            enabled,
                            found.definitionVersion(),
                            found.nextRunNo(),
                            found.createdBy(),
                            found.createdAt(),
                            found.updatedBy(),
                            found.updatedAt(),
                            found.deletedAt(),
                            found.stages()));
            return true;
        }

        private boolean softDelete(UUID tenantId, UUID id, Instant at) {
            PipelineDefinition found = findDefinition(tenantId, id, false).orElseThrow();
            if (runs.values().stream()
                    .anyMatch(row -> row.tenantId().equals(tenantId)
                            && row.definitionId().equals(id)
                            && !row.isTerminal())) {
                return false;
            }
            definitions.put(
                    id,
                    new PipelineDefinition(
                            found.id(),
                            found.tenantId(),
                            found.name(),
                            found.description(),
                            found.enabled(),
                            found.definitionVersion(),
                            found.nextRunNo(),
                            found.createdBy(),
                            found.createdAt(),
                            found.updatedBy(),
                            at,
                            at,
                            found.stages()));
            return true;
        }

        private PipelineRunCreation createRun(PipelineDefinition definition, PipelineRun requested) {
            PipelineDefinition found = findDefinition(
                            definition.tenantId(),
                            definition.id(),
                            requested.triggerSource() == PipelineTriggerSource.RERUN)
                    .orElseThrow(() -> new PipelineNotFoundException("pipeline definition not found"));
            if (!found.enabled()) {
                throw new PipelineDisabledException("pipeline is disabled");
            }
            if (requested.idempotencyKey() != null) {
                PipelineRun existing = runs.values().stream()
                        .filter(row -> row.tenantId().equals(definition.tenantId())
                                && row.definitionId().equals(definition.id())
                                && requested.idempotencyKey().equals(row.idempotencyKey()))
                        .findFirst()
                        .orElse(null);
                if (existing != null) {
                    return new PipelineRunCreation(existing, true);
                }
            }
            PipelineRun active = runs.values().stream()
                    .filter(row -> row.definitionId().equals(definition.id()) && !row.isTerminal())
                    .findFirst()
                    .orElse(null);
            if (active != null) {
                throw new PipelineConflictException("another pipeline run is already active", active.id());
            }
            PipelineRun allocated = requested.withRunNo(found.nextRunNo());
            definitions.put(
                    found.id(),
                    new PipelineDefinition(
                            found.id(),
                            found.tenantId(),
                            found.name(),
                            found.description(),
                            found.enabled(),
                            found.definitionVersion(),
                            found.nextRunNo() + 1,
                            found.createdBy(),
                            found.createdAt(),
                            found.updatedBy(),
                            found.updatedAt(),
                            found.deletedAt(),
                            found.stages()));
            runs.put(allocated.id(), allocated);
            return new PipelineRunCreation(allocated, false);
        }

        private PipelineRunPage history(UUID tenantId, UUID definitionId, Long before, int limit) {
            List<PipelineRun> rows = runs.values().stream()
                    .filter(row -> row.tenantId().equals(tenantId)
                            && row.definitionId().equals(definitionId))
                    .filter(row -> before == null || row.runNo() < before)
                    .sorted(Comparator.comparingLong(PipelineRun::runNo).reversed())
                    .limit(limit)
                    .toList();
            long next = rows.isEmpty()
                    ? (before == null ? 0 : before)
                    : rows.getLast().runNo();
            return new PipelineRunPage(rows, next);
        }

        private boolean finishRun(
                UUID tenantId,
                UUID runId,
                long token,
                PipelineRunStatus status,
                String code,
                String message,
                Instant at) {
            PipelineRun found = Optional.ofNullable(runs.get(runId))
                    .filter(row -> row.tenantId().equals(tenantId) && row.fencingToken() == token && !row.isTerminal())
                    .orElseThrow();
            runs.put(runId, withStatus(found, status, code, message, at));
            return true;
        }

        private boolean requestCancel(UUID tenantId, UUID runId, Instant deadline, Instant at) {
            PipelineRun found = Optional.ofNullable(runs.get(runId))
                    .filter(row ->
                            row.tenantId().equals(tenantId) && row.cancelRequestedAt() == null && !row.isTerminal())
                    .orElseThrow();
            runs.put(
                    runId,
                    new PipelineRun(
                            found.id(),
                            found.tenantId(),
                            found.definitionId(),
                            found.definitionVersion(),
                            found.definitionSnapshotJson(),
                            found.runNo(),
                            found.status(),
                            found.triggerSource(),
                            found.triggeredBy(),
                            found.idempotencyKey(),
                            found.rerunOf(),
                            at,
                            deadline,
                            found.startedAt(),
                            found.endedAt(),
                            found.errorCode(),
                            found.errorMessage(),
                            found.leaseOwnerInstanceId(),
                            found.leaseExpiresAt(),
                            found.heartbeatAt(),
                            found.fencingToken(),
                            found.createdAt(),
                            found.updatedAt()));
            return true;
        }

        private boolean requestStageCancel(UUID tenantId, UUID stageId, String token, Instant at) {
            PipelineStageRun found = Optional.ofNullable(stages.get(stageId))
                    .filter(row -> row.tenantId().equals(tenantId) && row.status() == PipelineStageStatus.RUNNING)
                    .orElseThrow();
            stages.put(
                    stageId,
                    new PipelineStageRun(
                            found.id(),
                            found.tenantId(),
                            found.runId(),
                            found.stageDefinitionId(),
                            found.stageKey(),
                            found.attempt(),
                            found.targetKey(),
                            found.targetKind(),
                            found.targetId(),
                            found.status(),
                            found.configVersion(),
                            found.configJson(),
                            found.resolvedConfigJson(),
                            found.upstreamStageRunId(),
                            found.buildRunId(),
                            found.releaseBatchId(),
                            found.scriptRunId(),
                            found.commandRunId(),
                            found.notificationDeliveryId(),
                            found.runnerId(),
                            found.logCursor(),
                            found.logBytes(),
                            found.buildLogCursor(),
                            found.logTruncated(),
                            found.artifactCount(),
                            found.errorCode(),
                            found.errorMessage(),
                            found.reason(),
                            found.timeoutDeadlineAt(),
                            at,
                            token,
                            found.cancelAckAt(),
                            found.cancelAckResult(),
                            found.startedAt(),
                            found.endedAt(),
                            found.createdAt(),
                            found.updatedAt()));
            return true;
        }

        private static PipelineRun withStatus(
                PipelineRun found, PipelineRunStatus status, String code, String message, Instant at) {
            return new PipelineRun(
                    found.id(),
                    found.tenantId(),
                    found.definitionId(),
                    found.definitionVersion(),
                    found.definitionSnapshotJson(),
                    found.runNo(),
                    status,
                    found.triggerSource(),
                    found.triggeredBy(),
                    found.idempotencyKey(),
                    found.rerunOf(),
                    found.cancelRequestedAt(),
                    found.cancelDeadlineAt(),
                    found.startedAt(),
                    status.isTerminal() ? at : found.endedAt(),
                    code,
                    message,
                    null,
                    null,
                    null,
                    found.fencingToken(),
                    found.createdAt(),
                    at);
        }
    }
}
