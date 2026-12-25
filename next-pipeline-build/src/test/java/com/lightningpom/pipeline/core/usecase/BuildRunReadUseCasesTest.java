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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildListener;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunNotFoundException;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildLogStream;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.StageExitResult;
import com.lightningpom.protocol.SvnBuildOpen;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SvnInfoResult;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The three reads around one build run: the history list, one poll, and the cancel that closes a run.
 *
 * <p>The stores are hand fakes because the decisions under test are the use cases' own: which row is found,
 * which refusal an unknown id gets, what the cancel writes before and after the machine answers.
 */
class BuildRunReadUseCasesTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f1"));
    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final AgentId RUNNER = AgentId.random();

    private final Configs configs = new Configs();
    private final Runs runs = new Runs();
    private final Gateway gateway = new Gateway();
    private final RecordingAudit audit = new RecordingAudit();
    private final AuditGapCounter gaps = new AuditGapCounter();

    @Test
    void theHistoryListsAndPagesOneConfigurationsRuns() {
        BuildConfig config = config();
        runs.add(run(UUID.randomUUID(), config.id(), BuildRunStatus.SUCCEEDED, 1));
        runs.add(run(UUID.randomUUID(), config.id(), BuildRunStatus.FAILED, 2));
        runs.add(run(UUID.randomUUID(), config.id(), BuildRunStatus.RUNNING, 3));
        ListBuildRunsUseCase useCase = new ListBuildRunsUseCase(configs, runs);

        assertEquals(3, useCase.list(OWNER, TENANT, config.id(), 10).size());

        PageResult<BuildRun> page = useCase.page(OWNER, TENANT, config.id(), new PageRequest(2, 1));
        assertEquals(1, page.records().size());
        assertEquals(2, page.records().getFirst().buildNo());
        assertEquals(3, page.total());

        assertThrows(IllegalArgumentException.class, () -> useCase.list(OWNER, TENANT, config.id(), 0));
        assertThrows(IllegalArgumentException.class, () -> useCase.list(OWNER, TENANT, config.id(), 201));
        assertThrows(BuildConfigNotFoundException.class, () -> useCase.list(OWNER, TENANT, UUID.randomUUID(), 10));
        assertThrows(
                BuildConfigNotFoundException.class,
                () -> useCase.page(OWNER, TENANT, UUID.randomUUID(), new PageRequest(1, 10)));
    }

    @Test
    void onePollReturnsTheRowAndTheChunksTheGatewayStillHolds() {
        BuildConfig config = config();
        BuildRun run = run(UUID.randomUUID(), config.id(), BuildRunStatus.RUNNING, 1);
        runs.add(run);
        gateway.chunks = List.of(new BuildLogChunk(run.id().toString(), 3, BuildLogStream.STDOUT, "building"));
        ViewBuildRunUseCase useCase = new ViewBuildRunUseCase(runs, configs, gateway);

        var snapshot = useCase.view(OWNER, TENANT, config.id(), run.id(), 2, 10);

        assertEquals(run.id(), snapshot.run().id());
        assertEquals(1, snapshot.chunks().size());
        assertEquals(3, snapshot.chunks().getFirst().sequence());
        assertEquals(10, gateway.lastLimit);

        assertThrows(IllegalArgumentException.class, () -> useCase.view(OWNER, TENANT, config.id(), run.id(), -1, 10));
        assertThrows(IllegalArgumentException.class, () -> useCase.view(OWNER, TENANT, config.id(), run.id(), 0, 0));
        assertThrows(IllegalArgumentException.class, () -> useCase.view(OWNER, TENANT, config.id(), run.id(), 0, 1001));
        assertThrows(
                BuildRunNotFoundException.class,
                () -> useCase.view(OWNER, TENANT, config.id(), UUID.randomUUID(), 0, 10));
        assertThrows(
                BuildRunNotFoundException.class, () -> useCase.view(OWNER, TENANT, UUID.randomUUID(), run.id(), 0, 10));
    }

    @Test
    void aViewWithoutTheConfigStoreStillAnswers() {
        BuildConfig config = config();
        BuildRun run = run(UUID.randomUUID(), config.id(), BuildRunStatus.RUNNING, 1);
        runs.add(run);

        var snapshot = new ViewBuildRunUseCase(runs, gateway).view(OWNER, TENANT, config.id(), run.id(), 0, 10);

        assertEquals(run.id(), snapshot.run().id());
    }

    @Test
    void cancelFilesARequestAndNamesItOnTheChain() {
        BuildConfig config = config();
        BuildRun run = run(UUID.randomUUID(), config.id(), BuildRunStatus.RUNNING, 1);
        runs.add(run);
        CancelBuildRunUseCase useCase =
                new CancelBuildRunUseCase(runs, configs, gateway, audit, NoTransactionUnitOfWork.INSTANCE, gaps);

        BuildRun cancelled = useCase.cancel(OWNER, TENANT, config.id(), run.id(), NOW.plusSeconds(5));

        assertEquals(BuildRunStatus.RUNNING, cancelled.status());
        assertNotNull(cancelled.cancelRequestedAt());
        assertNotNull(cancelled.cancelDeadlineAt());
        assertNotNull(cancelled.cancelAckToken());
        assertTrue(gateway.cancelCalled);
        assertEquals("build.cancel", audit.byAction("build.cancel").action());
        assertTrue(audit.byAction("build.cancel").target().endsWith(run.id().toString()));
        assertEquals(0, gaps.count());
    }

    @Test
    void aCleanAckClosesTheRunAndAnUnconfirmedTreeDoesNot() {
        BuildConfig config = config();
        BuildRun run = run(UUID.randomUUID(), config.id(), BuildRunStatus.RUNNING, 1);
        runs.add(run);
        CancelBuildRunUseCase useCase =
                new CancelBuildRunUseCase(runs, configs, gateway, audit, NoTransactionUnitOfWork.INSTANCE, gaps);
        BuildRun pending = useCase.cancel(OWNER, TENANT, config.id(), run.id(), NOW.plusSeconds(5));

        assertTrue(runs.acknowledgeCancel(
                TENANT, run.id(), pending.cancelAckToken(), StageExitResult.EXITED, false, NOW.plusSeconds(6)));
        assertEquals(
                BuildRunStatus.FAILED, runs.find(TENANT, run.id()).orElseThrow().status());
        assertEquals(
                BuildRun.CANCEL_TIMEOUT,
                runs.find(TENANT, run.id()).orElseThrow().failureReason());
    }

    @Test
    void aConfirmedAckCancelsAndRepeatedCancelIsIdempotent() {
        BuildConfig config = config();
        BuildRun run = run(UUID.randomUUID(), config.id(), BuildRunStatus.RUNNING, 1);
        runs.add(run);
        CancelBuildRunUseCase useCase =
                new CancelBuildRunUseCase(runs, configs, gateway, audit, NoTransactionUnitOfWork.INSTANCE, gaps);
        BuildRun pending = useCase.cancel(OWNER, TENANT, config.id(), run.id(), NOW.plusSeconds(5));
        BuildRun repeated = useCase.cancel(OWNER, TENANT, config.id(), run.id(), NOW.plusSeconds(6));
        assertEquals(pending.cancelAckToken(), repeated.cancelAckToken());
        assertTrue(runs.acknowledgeCancel(
                TENANT, run.id(), pending.cancelAckToken(), StageExitResult.EXITED, true, NOW.plusSeconds(7)));
        assertEquals(
                BuildRunStatus.CANCELLED,
                runs.find(TENANT, run.id()).orElseThrow().status());
    }

    @Test
    void aTerminalRunIsReturnedWithoutAskingTheMachine() {
        BuildConfig config = config();
        BuildRun run = run(UUID.randomUUID(), config.id(), BuildRunStatus.CANCELLED, 1);
        runs.add(run);
        CancelBuildRunUseCase useCase =
                new CancelBuildRunUseCase(runs, configs, gateway, audit, NoTransactionUnitOfWork.INSTANCE, gaps);

        BuildRun answer = useCase.cancel(OWNER, TENANT, config.id(), run.id(), NOW.plusSeconds(5));

        assertEquals(BuildRunStatus.CANCELLED, answer.status());
        assertFalse(gateway.cancelCalled);
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void anUnreachableRunnerEndsTheRunAsRunnerLost() {
        BuildConfig config = config();
        BuildRun run = run(UUID.randomUUID(), config.id(), BuildRunStatus.RUNNING, 1);
        runs.add(run);
        gateway.cancelFailure = new AgentUnreachableException("runner session is gone");
        CancelBuildRunUseCase useCase =
                new CancelBuildRunUseCase(runs, configs, gateway, audit, NoTransactionUnitOfWork.INSTANCE, gaps);

        BuildRun answer = useCase.cancel(OWNER, TENANT, config.id(), run.id(), NOW.plusSeconds(5));

        assertEquals(BuildRunStatus.FAILED, answer.status());
        assertEquals(BuildRun.RUNNER_LOST, answer.failureReason());
        assertTrue(audit.events.isEmpty(), "the lost session is not a cancelled run, so nothing is signed");
    }

    @Test
    void anAppendFailureIsCountedAsAChainGapAndTheStopStillStands() {
        BuildConfig config = config();
        BuildRun run = run(UUID.randomUUID(), config.id(), BuildRunStatus.RUNNING, 1);
        runs.add(run);
        UnitOfWork broken = new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                throw new IllegalStateException("the chain is down");
            }
        };
        CancelBuildRunUseCase useCase = new CancelBuildRunUseCase(runs, configs, gateway, audit, broken, gaps);

        BuildRun answer = useCase.cancel(OWNER, TENANT, config.id(), run.id(), NOW.plusSeconds(5));

        assertEquals(BuildRunStatus.RUNNING, answer.status());
        assertNotNull(answer.cancelRequestedAt());
        assertEquals(1, gaps.count());
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void theFiveArgumentConstructorCancelsWithoutTheParentRowCheck() {
        BuildConfig config = config();
        BuildRun run = run(UUID.randomUUID(), config.id(), BuildRunStatus.RUNNING, 1);
        runs.add(run);
        CancelBuildRunUseCase useCase =
                new CancelBuildRunUseCase(runs, gateway, audit, NoTransactionUnitOfWork.INSTANCE, gaps);

        assertEquals(
                BuildRunStatus.RUNNING,
                useCase.cancel(OWNER, TENANT, config.id(), run.id(), NOW.plusSeconds(5))
                        .status());
    }

    @Test
    void anUnknownRunIsNotFoundBeforeAnythingIsSent() {
        BuildConfig config = config();
        CancelBuildRunUseCase useCase =
                new CancelBuildRunUseCase(runs, configs, gateway, audit, NoTransactionUnitOfWork.INSTANCE, gaps);

        assertThrows(
                BuildRunNotFoundException.class,
                () -> useCase.cancel(OWNER, TENANT, config.id(), UUID.randomUUID(), NOW));
        assertFalse(gateway.cancelCalled);
    }

    private BuildConfig config() {
        BuildConfig config = new BuildConfig(
                UUID.randomUUID(),
                TENANT,
                "widget-main",
                UUID.randomUUID(),
                "main",
                "mvn -B package",
                List.of("target/app.jar"),
                14,
                NOW,
                "owner-1",
                NOW,
                "owner-1");
        configs.rows.put(config.id(), config);
        return config;
    }

    private static BuildRun run(UUID id, UUID configId, BuildRunStatus status, long buildNo) {
        Instant started = status == BuildRunStatus.QUEUED ? null : NOW;
        Instant finished = status.isTerminal() ? NOW.plusSeconds(60) : null;
        return new BuildRun(
                id,
                TENANT,
                configId,
                buildNo,
                status,
                RUNNER,
                "owner-1",
                NOW,
                started,
                finished,
                status == BuildRunStatus.SUCCEEDED ? 0 : null,
                status == BuildRunStatus.FAILED ? BuildRun.RUNNER_LOST : null,
                false);
    }

    private static final class Configs implements BuildConfigStore {

        private final Map<UUID, BuildConfig> rows = new LinkedHashMap<>();

        @Override
        public List<BuildConfig> list(TenantId tenant) {
            return List.copyOf(rows.values());
        }

        @Override
        public Optional<BuildConfig> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public Optional<BuildConfig> findById(UUID id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public Optional<BuildConfig> findByName(TenantId tenant, String name) {
            return rows.values().stream()
                    .filter(config -> config.name().equals(name))
                    .findFirst();
        }

        @Override
        public List<BuildConfig> listByRepository(TenantId tenant, UUID repositoryId) {
            return rows.values().stream()
                    .filter(config -> config.repositoryId().equals(repositoryId))
                    .toList();
        }

        @Override
        public void create(BuildConfig config) {
            rows.put(config.id(), config);
        }

        @Override
        public boolean update(BuildConfig config, Instant expectedUpdatedAt) {
            return false;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return rows.remove(id) != null;
        }
    }

    private static final class Runs implements BuildRunStore {

        private final Map<UUID, BuildRun> rows = new LinkedHashMap<>();

        void add(BuildRun run) {
            rows.put(run.id(), run);
        }

        @Override
        public BuildRun createQueued(
                TenantId tenant, UUID id, UUID configId, AgentId runnerId, String requestedBy, Instant requestedAt) {
            BuildRun run = new BuildRun(
                    id,
                    tenant,
                    configId,
                    rows.size() + 1,
                    BuildRunStatus.QUEUED,
                    runnerId,
                    requestedBy,
                    requestedAt,
                    null,
                    null,
                    null,
                    null,
                    false);
            rows.put(id, run);
            return run;
        }

        @Override
        public Optional<BuildRun> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public List<BuildRun> recent(TenantId tenant, UUID configId, int limit) {
            return rows.values().stream()
                    .filter(run -> run.configId().equals(configId))
                    .limit(limit)
                    .toList();
        }

        @Override
        public boolean requestCancel(TenantId tenant, UUID id, String ackToken, Instant deadline, Instant requestedAt) {
            BuildRun old = rows.get(id);
            if (old == null || old.isTerminal() || old.cancelRequestedAt() != null) {
                return false;
            }
            rows.put(
                    id,
                    new BuildRun(
                            old.id(),
                            old.tenant(),
                            old.configId(),
                            old.buildNo(),
                            old.status(),
                            old.runnerId(),
                            old.requestedBy(),
                            old.requestedAt(),
                            old.startedAt(),
                            old.finishedAt(),
                            old.exitCode(),
                            old.failureReason(),
                            old.logTruncated(),
                            old.commitSha(),
                            old.sourceRevision(),
                            requestedAt,
                            deadline,
                            ackToken,
                            null,
                            null));
            return true;
        }

        @Override
        public boolean acknowledgeCancel(
                TenantId tenant,
                UUID id,
                String ackToken,
                StageExitResult result,
                boolean descendantsExited,
                Instant at) {
            BuildRun old = rows.get(id);
            if (old == null || !ackToken.equals(old.cancelAckToken()) || old.isTerminal()) {
                return false;
            }
            boolean clean =
                    descendantsExited && (result == StageExitResult.EXITED || result == StageExitResult.ALREADY_EXITED);
            rows.put(
                    id,
                    new BuildRun(
                            old.id(),
                            old.tenant(),
                            old.configId(),
                            old.buildNo(),
                            clean ? BuildRunStatus.CANCELLED : BuildRunStatus.FAILED,
                            old.runnerId(),
                            old.requestedBy(),
                            old.requestedAt(),
                            old.startedAt(),
                            at,
                            null,
                            clean ? null : BuildRun.CANCEL_TIMEOUT,
                            old.logTruncated(),
                            old.commitSha(),
                            old.sourceRevision(),
                            old.cancelRequestedAt(),
                            old.cancelDeadlineAt(),
                            old.cancelAckToken(),
                            at,
                            (clean ? result : StageExitResult.TIMEOUT).name()));
            return true;
        }

        @Override
        public Optional<String> findLastSucceededCommit(TenantId tenant, UUID configId) {
            return Optional.empty();
        }

        @Override
        public boolean markRunning(TenantId tenant, UUID id, Instant startedAt) {
            return false;
        }

        @Override
        public boolean finish(
                TenantId tenant,
                UUID id,
                BuildRunStatus status,
                Integer exitCode,
                String failureReason,
                String commitSha,
                String sourceRevision,
                boolean logTruncated,
                Instant finishedAt) {
            BuildRun old = rows.get(id);
            rows.put(
                    id,
                    new BuildRun(
                            old.id(),
                            old.tenant(),
                            old.configId(),
                            old.buildNo(),
                            status,
                            old.runnerId(),
                            old.requestedBy(),
                            old.requestedAt(),
                            old.startedAt(),
                            finishedAt,
                            exitCode,
                            failureReason,
                            logTruncated,
                            commitSha,
                            sourceRevision));
            return true;
        }
    }

    private static final class Gateway implements BuildGateway {

        private List<BuildLogChunk> chunks = List.of();
        private int lastLimit;
        private boolean cancelCalled;
        private String ackToken;
        private String pipelineRunId;
        private String stageRunId;
        private RuntimeException cancelFailure;

        @Override
        public AgentRecord chooseRunner(TenantId tenant, String requestedRunnerId, RepositoryKind kind) {
            return new AgentRecord(RUNNER, TENANT, "runner-1", "00", "1.0", NOW, NOW, null, SubjectKind.RUNNER);
        }

        @Override
        public void open(AgentRecord runner, BuildOpen request, BuildListener listener) {
            throw new UnsupportedOperationException("not used by the read tests");
        }

        @Override
        public void openDocker(AgentRecord runner, DockerBuildOpen request, BuildListener listener) {
            throw new UnsupportedOperationException("not used by the read tests");
        }

        @Override
        public void openSvn(AgentRecord runner, SvnBuildOpen request, BuildListener listener) {
            throw new UnsupportedOperationException("not used by the read tests");
        }

        @Override
        public SvnInfoResult readSvnRevision(AgentRecord runner, SvnInfoRequest request) {
            throw new UnsupportedOperationException("not used by the read tests");
        }

        @Override
        public void cancel(
                AgentId runnerId,
                String requestId,
                String runId,
                String stageRunId,
                int attempt,
                String ackToken,
                boolean ackRequired) {
            if (cancelFailure != null) {
                throw cancelFailure;
            }
            cancelCalled = true;
            this.ackToken = ackToken;
            this.pipelineRunId = runId;
            this.stageRunId = stageRunId;
        }

        @Override
        public List<BuildLogChunk> chunks(String requestId, long after, int limit) {
            lastLimit = limit;
            return chunks;
        }
    }
}
