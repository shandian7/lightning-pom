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

import static com.lightningpom.pipeline.core.build.BuildReleaseRefusedException.Reason;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildListener;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseNotFoundException;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunNotFoundException;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.BuildType;
import com.lightningpom.core.build.GitCredentials;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.docker.DockerRegistryNotFoundException;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.page.PageSlices;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.BuildRunnerUnavailableException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseDriver;
import com.lightningpom.pipeline.core.build.BuildReleaseRefusedException;
import com.lightningpom.pipeline.core.build.BuildReleaseStep;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.usecase.CancelBuildRunUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildReleasesUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildRunsUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildRunUseCase;
import com.lightningpom.pipeline.core.usecase.ViewBuildReleaseStepsUseCase;
import com.lightningpom.pipeline.core.usecase.ViewBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.ViewBuildRunUseCase;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildLogStream;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.StageExitResult;
import com.lightningpom.protocol.SvnBuildOpen;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SvnInfoResult;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

/**
 * The build-run routes' own layer, without a servlet context: the three use cases driven through real
 * instances with in-memory ports, and the controller's parsing and view mapping on top.
 *
 * <p>What is measured here is the part the store test cannot reach: that a start writes a queued row and
 * sends the frame with the run's own id, that a send failure ends the row as unreachable, that a cancel of a
 * finished run sends nothing, that a poll is scoped to its configuration and carries the {@code after}
 * cursor, and that a rolled-back audit is counted as a gap instead of vanishing. The HTTP status itself is
 * the controller's record annotations; the answer codes live in the advice's own test.
 *
 * <p>Runs in both profiles, which is also what holds the cluster coverage floor for a controller whose HTTP
 * test is standalone-delivery.
 */
class BuildRunControllerTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OPERATOR = new Principal("op-1", TENANT, Set.of(Role.OPERATOR));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final UUID REPOSITORY = UUID.randomUUID();
    private static final UUID CONFIG = UUID.randomUUID();
    private static final AgentRecord RUNNER =
            new AgentRecord(AgentId.random(), TENANT, "builder-1", "00", "1.0.0", NOW, NOW, null, SubjectKind.RUNNER);
    private static final AgentRecord TARGET =
            new AgentRecord(AgentId.random(), TENANT, "web-01", "00", "1.0.0", NOW, NOW, null, SubjectKind.AGENT);

    @Test
    void startWritesQueuedThenRunningAndSendsTheFrameWithTheRunId() {
        World world = new World();
        BuildRunController controller = world.controller();

        var accepted = controller.start(OPERATOR, CONFIG.toString(), new StartRun(null, null));

        BuildRun run = world.runs.find(TENANT, runId(accepted)).orElseThrow();
        assertEquals(BuildRunStatus.RUNNING, run.status());
        assertEquals(1, run.buildNo());
        assertEquals(RUNNER.id(), run.runnerId());
        assertEquals(1, world.gateway.opened.size());
        BuildOpen open = world.gateway.opened.getFirst();
        assertEquals(runId(accepted).toString(), open.requestId(), "the run's own id is the wire request id");
        assertEquals(CONFIG.toString(), open.configId());
        assertEquals("main", open.branch());
        assertEquals("mvn -B package", open.buildCommand());
        assertEquals("ops", open.auth().username());
        assertEquals("token", open.auth().password());
        assertEquals(1, world.audit.events.size());
        assertEquals("build.run", world.audit.events.getFirst().action());
    }

    @Test
    void anSvnStartSendsTheSvnFrameAndTheRevisionFromTheBranchField() {
        World world = new World();
        world.repositories.svn = true;
        world.configs.row = new BuildConfig(
                CONFIG,
                TENANT,
                "widget-main",
                REPOSITORY,
                "42",
                "mvn -B package",
                List.of("target/app.jar"),
                14,
                NOW,
                "owner-1",
                NOW,
                "owner-1");
        BuildRunController controller = world.controller();

        var accepted = controller.start(OPERATOR, CONFIG.toString(), new StartRun(null, null));

        assertEquals(1, world.gateway.openedSvn.size());
        var open = world.gateway.openedSvn.getFirst();
        assertEquals(runId(accepted).toString(), open.requestId());
        assertEquals("svn://svn.example.com/acme/trunk", open.repositoryUrl());
        assertEquals("42", open.revision());
        assertEquals("ops", open.auth().username());
        assertEquals("token", open.auth().password());
        assertEquals("mvn -B package", open.buildCommand());
        assertEquals(
                "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n",
                open.trustAnchor(),
                "the repository row's anchor travels with the frame");
        assertTrue(world.gateway.opened.isEmpty(), "no git frame is sent for an SVN repository");
    }

    @Test
    void startWithoutARunnerAnswersTheGatewaysRefusalAndWritesNoRow() {
        World world = new World();
        world.gateway.runner = null;
        BuildRunController controller = world.controller();

        assertThrows(BuildRunnerUnavailableException.class, () -> controller.start(OPERATOR, CONFIG.toString(), null));
        assertTrue(world.runs.rows.isEmpty(), "a start no machine can take is not a row that pretends it queued");
        assertTrue(world.audit.events.isEmpty());
    }

    @Test
    void aStartWhoseFrameCannotBeSentEndsTheRowAsUnreachable() {
        World world = new World();
        world.gateway.failOpen = true;
        BuildRunController controller = world.controller();

        assertThrows(AgentUnreachableException.class, () -> controller.start(OPERATOR, CONFIG.toString(), null));
        BuildRun run = world.runs.rows.values().iterator().next();
        assertEquals(BuildRunStatus.FAILED, run.status());
        assertEquals(BuildRun.RUNNER_UNREACHABLE, run.failureReason());
    }

    @Test
    void aRolledBackAuditIsCountedAsAGapAndTheCallStillAnswers() {
        World world = new World();
        world.audit.fail = true;
        BuildRunController controller = world.controller();

        var accepted = controller.start(OPERATOR, CONFIG.toString(), null);

        assertEquals(1, world.gaps.count(), "the machine was already asked; the lost row is a gap, not a silence");
        assertEquals(
                BuildRunStatus.RUNNING,
                world.runs.find(TENANT, runId(accepted)).orElseThrow().status());
    }

    @Test
    void aPollIsScopedToItsConfigurationAndCarriesTheCursor() {
        World world = new World();
        BuildRunController controller = world.controller();
        var accepted = controller.start(OPERATOR, CONFIG.toString(), null);
        world.gateway.chunks.add(new BuildLogChunk(runId(accepted).toString(), 4, BuildLogStream.STDOUT, "line\n"));

        RunView view =
                controller.view(OPERATOR, CONFIG.toString(), runId(accepted).toString(), 3, 10);

        assertEquals("RUNNING", view.status());
        assertEquals(1, view.chunks().size());
        assertEquals(4, view.chunks().getFirst().sequence());
        assertEquals("STDOUT", view.chunks().getFirst().stream());
        assertEquals(3, world.gateway.after, "the caller's cursor reaches the transcript read");
        assertEquals(10, world.gateway.limit);
        assertThrows(
                BuildRunNotFoundException.class,
                () -> controller.view(
                        OPERATOR, UUID.randomUUID().toString(), runId(accepted).toString(), 0, 10),
                "a run read through another configuration is the same 404 as one that never existed");
    }

    @Test
    void cancelStopsOnceAndAFinishedRunIsNotStoppedAgain() {
        World world = new World();
        BuildRunController controller = world.controller();
        var accepted = controller.start(OPERATOR, CONFIG.toString(), null);

        controller.cancel(OPERATOR, CONFIG.toString(), runId(accepted).toString());
        assertEquals(1, world.gateway.cancelled.size());
        assertEquals(runId(accepted).toString(), world.gateway.cancelled.getFirst());
        BuildRun cancelling = world.runs.find(TENANT, runId(accepted)).orElseThrow();
        assertEquals(
                BuildRunStatus.RUNNING,
                cancelling.status(),
                "the row stays active until the runner confirms the process tree is gone");
        assertNotNull(cancelling.cancelRequestedAt(), "the cancel request is on the row");
        assertNotNull(cancelling.cancelAckToken(), "the row carries the token the acknowledgement answers");
        assertEquals(
                cancelling.cancelAckToken(),
                world.gateway.cancelFrames.getFirst().ackToken(),
                "the frame carries the token the row is waiting for");
        assertTrue(world.gateway.cancelFrames.getFirst().ackRequired(), "the frame asks for an acknowledgement");

        // The runner confirms the whole tree is gone: only then is the row cancelled.
        assertTrue(world.runs.acknowledgeCancel(
                TENANT, runId(accepted), cancelling.cancelAckToken(), StageExitResult.EXITED, true, NOW));
        assertEquals(
                BuildRunStatus.CANCELLED,
                world.runs.find(TENANT, runId(accepted)).orElseThrow().status());

        // The second cancel finds a terminal row: no frame, no second audit row, no error.
        controller.cancel(OPERATOR, CONFIG.toString(), runId(accepted).toString());
        assertEquals(1, world.gateway.cancelled.size());
        assertEquals(1, world.audit.cancels(), "only the first cancel is an event");
    }

    @Test
    void aCancelWhoseFrameCannotReachTheRunnerEndsTheRowAsLost() {
        World world = new World();
        BuildRunController controller = world.controller();
        var accepted = controller.start(OPERATOR, CONFIG.toString(), null);
        world.gateway.failCancel = true;

        controller.cancel(OPERATOR, CONFIG.toString(), runId(accepted).toString());

        BuildRun run = world.runs.find(TENANT, runId(accepted)).orElseThrow();
        assertEquals(BuildRunStatus.FAILED, run.status());
        assertEquals(BuildRun.RUNNER_LOST, run.failureReason());
        assertNull(run.exitCode());
        assertEquals(0, world.audit.cancels(), "a cancel that was not delivered is not an action that happened");
    }

    /** Runs the work on this thread: the tests are about what the use case asks, not about transactions. */
    private static final UnitOfWork INLINE = new UnitOfWork() {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    };

    private static UUID runId(ResponseEntity<Accepted> accepted) {
        return Objects.requireNonNull(accepted.getBody(), "the 202 body").runId();
    }

    static final class World {

        final Runs runs = new Runs();
        final Gateway gateway = new Gateway(runs);
        final Audit audit = new Audit();
        final AuditGapCounter gaps = new AuditGapCounter();
        final Configs configs = new Configs();
        final Repositories repositories = new Repositories();
        final Registries registries = new Registries();
        final StartBuildRunUseCase start = new StartBuildRunUseCase(
                configs,
                repositories,
                new Cipher(),
                registries,
                new RegistryCipher(),
                runs,
                gateway,
                audit,
                INLINE,
                gaps);
        final CancelBuildRunUseCase cancel = new CancelBuildRunUseCase(runs, gateway, audit, INLINE, gaps);
        final ViewBuildRunUseCase view = new ViewBuildRunUseCase(runs, gateway);
        final ListBuildRunsUseCase history = new ListBuildRunsUseCase(configs, runs);
        final Releases releases = new Releases();
        final Steps steps = new Steps();
        final ReleaseDriver releaseDriver = new ReleaseDriver();
        final StartBuildReleaseUseCase startRelease = new StartBuildReleaseUseCase(
                configs,
                runs,
                releases,
                new Agents(),
                com.lightningpom.contract.support.ContractAdapters.scriptStore(new Scripts()),
                releaseDriver,
                audit,
                INLINE,
                gaps);
        final ViewBuildReleaseUseCase viewRelease = new ViewBuildReleaseUseCase(releases);
        final ListBuildReleasesUseCase listReleases = new ListBuildReleasesUseCase(configs, runs, releases);
        final ViewBuildReleaseStepsUseCase viewReleaseSteps = new ViewBuildReleaseStepsUseCase(releases, steps);

        BuildRunController controller() {
            return new BuildRunController(
                    start,
                    view,
                    cancel,
                    history,
                    startRelease,
                    viewRelease,
                    listReleases,
                    viewReleaseSteps,
                    Clock.systemUTC());
        }

        /** One successful row: the history a "new commit only" start compares against. */
        BuildRun seedSucceeded(String commitSha) {
            BuildRun run = runs.createQueued(TENANT, UUID.randomUUID(), CONFIG, RUNNER.id(), "owner-1", NOW);
            runs.markRunning(TENANT, run.id(), NOW);
            runs.finish(TENANT, run.id(), BuildRunStatus.SUCCEEDED, 0, null, commitSha, false, NOW);
            return runs.find(TENANT, run.id()).orElseThrow();
        }
    }

    /** The configuration and repository a start reads; one row each, answered by id. */
    static final class Configs implements BuildConfigStore {

        /** What the next start reads; a test swaps it for the container shape without another fake. */
        BuildConfig row = config();

        @Override
        public List<BuildConfig> list(TenantId tenant) {
            return List.of(row);
        }

        @Override
        public Optional<BuildConfig> find(TenantId tenant, UUID id) {
            return CONFIG.equals(id) ? Optional.of(row) : Optional.empty();
        }

        @Override
        public Optional<BuildConfig> findByName(TenantId tenant, String name) {
            return Optional.of(row);
        }

        @Override
        public List<BuildConfig> listByRepository(TenantId tenant, UUID repositoryId) {
            return List.of();
        }

        @Override
        public void create(BuildConfig config) {}

        @Override
        public boolean update(BuildConfig config, Instant expectedUpdatedAt) {
            return false;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return false;
        }

        /** The container shape whose tag names a registry, which is what a push needs. */
        private static BuildConfig dockerPushConfig() {
            return new BuildConfig(
                    CONFIG,
                    TENANT,
                    "widget-image",
                    REPOSITORY,
                    "main",
                    null,
                    BuildType.DOCKER,
                    "docker/Dockerfile",
                    "registry.example.com/team/widget:1.2",
                    List.of("target/app.jar"),
                    14,
                    NOW,
                    "owner-1",
                    NOW,
                    "owner-1");
        }

        private static BuildConfig dockerConfig() {
            return new BuildConfig(
                    CONFIG,
                    TENANT,
                    "widget-image",
                    REPOSITORY,
                    "main",
                    null,
                    BuildType.DOCKER,
                    "docker/Dockerfile",
                    "team/widget:1.2",
                    List.of("target/app.jar"),
                    14,
                    NOW,
                    "owner-1",
                    NOW,
                    "owner-1");
        }

        private static BuildConfig config() {
            return new BuildConfig(
                    CONFIG,
                    TENANT,
                    "widget-main",
                    REPOSITORY,
                    "main",
                    "mvn -B package",
                    List.of("target/app.jar"),
                    14,
                    NOW,
                    "owner-1",
                    NOW,
                    "owner-1");
        }

        /** The same configuration with the automatic triggers' filter turned on. */
        private static BuildConfig newCommitOnlyConfig() {
            return new BuildConfig(
                    CONFIG,
                    TENANT,
                    "widget-main",
                    REPOSITORY,
                    "main",
                    "mvn -B package",
                    BuildType.SHELL,
                    null,
                    null,
                    List.of("target/app.jar"),
                    14,
                    NOW,
                    "owner-1",
                    NOW,
                    "owner-1",
                    null,
                    true);
        }

        @Override
        public Optional<BuildConfig> findById(UUID id) {
            return list(TenantId.STANDALONE).stream()
                    .filter(config -> config.id().equals(id))
                    .findFirst();
        }
    }

    private static final class Repositories implements GitRepositoryStore {

        boolean svn;

        @Override
        public List<GitRepository> list(TenantId tenant) {
            return List.of(repository());
        }

        @Override
        public Optional<GitRepository> find(TenantId tenant, UUID id) {
            return REPOSITORY.equals(id) ? Optional.of(repository()) : Optional.empty();
        }

        @Override
        public Optional<GitRepository> findByUrl(TenantId tenant, String url) {
            return Optional.of(repository());
        }

        @Override
        public void create(GitRepository repository) {}

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return false;
        }

        private GitRepository repository() {
            if (svn) {
                return GitRepository.svn(
                        REPOSITORY,
                        TENANT,
                        "svn://svn.example.com/acme/trunk",
                        "svn-ops",
                        new SealedSecret("sealed-svn", 1),
                        "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n",
                        "owner-1",
                        NOW);
            }
            return new GitRepository(
                    REPOSITORY,
                    TENANT,
                    "https://git.example.com/acme/widget.git",
                    "ops",
                    new SealedSecret("sealed-1", 1),
                    "owner-1",
                    NOW);
        }
    }

    private static final class Cipher implements GitRepositoryCipher {

        @Override
        public SealedSecret seal(GitCredentials credentials) {
            return new SealedSecret("sealed-1", 1);
        }

        @Override
        public GitCredentials open(SealedSecret sealed) {
            return new GitCredentials("ops", "token", null);
        }
    }

    /** The run rows with the same compare-and-set the adapter's SQL has, so the use cases see one answer. */
    static final class Runs implements BuildRunStore {

        final Map<UUID, BuildRun> rows = new LinkedHashMap<>();
        private long nextNumber = 1;

        @Override
        public BuildRun createQueued(
                TenantId tenant, UUID id, UUID configId, AgentId runnerId, String requestedBy, Instant requestedAt) {
            long number = nextNumber++;
            BuildRun run = new BuildRun(
                    id,
                    tenant,
                    configId,
                    number,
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
            return Optional.ofNullable(rows.get(id)).filter(run -> run.tenant().equals(tenant));
        }

        @Override
        public List<BuildRun> recent(TenantId tenant, UUID configId, int limit) {
            return rows.values().stream()
                    .filter(run -> run.tenant().equals(tenant) && run.configId().equals(configId))
                    .sorted(Comparator.comparingLong(BuildRun::buildNo).reversed())
                    .limit(limit)
                    .toList();
        }

        @Override
        public Optional<String> findLastSucceededCommit(TenantId tenant, UUID configId) {
            return rows.values().stream()
                    .filter(run -> run.tenant().equals(tenant))
                    .filter(run -> run.configId().equals(configId))
                    .filter(run -> run.status() == BuildRunStatus.SUCCEEDED && run.commitSha() != null)
                    .max(Comparator.comparingLong(BuildRun::buildNo))
                    .map(BuildRun::commitSha);
        }

        @Override
        public boolean requestCancel(TenantId tenant, UUID id, String ackToken, Instant deadline, Instant requestedAt) {
            BuildRun run = rows.get(id);
            if (run == null || !run.tenant().equals(tenant) || run.isTerminal() || run.cancelRequestedAt() != null) {
                return false;
            }
            rows.put(id, withCancel(run, requestedAt, deadline, ackToken, null, null));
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
            BuildRun run = rows.get(id);
            if (run == null
                    || !run.tenant().equals(tenant)
                    || run.isTerminal()
                    || run.cancelAckAt() != null
                    || run.cancelAckToken() == null
                    || !run.cancelAckToken().equals(ackToken)) {
                return false;
            }
            boolean clean =
                    descendantsExited && (result == StageExitResult.EXITED || result == StageExitResult.ALREADY_EXITED);
            String recorded = clean ? result.name() : StageExitResult.TIMEOUT.name();
            rows.put(
                    id,
                    withCancel(
                            run,
                            run.cancelRequestedAt(),
                            run.cancelDeadlineAt(),
                            run.cancelAckToken(),
                            at,
                            recorded,
                            clean ? BuildRunStatus.CANCELLED : BuildRunStatus.FAILED,
                            clean ? null : BuildRun.CANCEL_TIMEOUT,
                            at));
            return true;
        }

        /** Rewrites the cancel columns of one row without touching the rest of the history it keeps. */
        private static BuildRun withCancel(
                BuildRun run,
                Instant cancelRequestedAt,
                Instant cancelDeadlineAt,
                String cancelAckToken,
                Instant cancelAckAt,
                String cancelAckResult) {
            return withCancel(
                    run,
                    cancelRequestedAt,
                    cancelDeadlineAt,
                    cancelAckToken,
                    cancelAckAt,
                    cancelAckResult,
                    run.status(),
                    run.failureReason(),
                    run.finishedAt());
        }

        private static BuildRun withCancel(
                BuildRun run,
                Instant cancelRequestedAt,
                Instant cancelDeadlineAt,
                String cancelAckToken,
                Instant cancelAckAt,
                String cancelAckResult,
                BuildRunStatus status,
                String failureReason,
                Instant finishedAt) {
            return new BuildRun(
                    run.id(),
                    run.tenant(),
                    run.configId(),
                    run.buildNo(),
                    status,
                    run.runnerId(),
                    run.requestedBy(),
                    run.requestedAt(),
                    run.startedAt(),
                    finishedAt,
                    run.exitCode(),
                    failureReason,
                    run.logTruncated(),
                    run.commitSha(),
                    run.sourceRevision(),
                    cancelRequestedAt,
                    cancelDeadlineAt,
                    cancelAckToken,
                    cancelAckAt,
                    cancelAckResult);
        }

        @Override
        public boolean markRunning(TenantId tenant, UUID id, Instant startedAt) {
            return transition(
                    tenant,
                    id,
                    run -> new BuildRun(
                            run.id(),
                            run.tenant(),
                            run.configId(),
                            run.buildNo(),
                            BuildRunStatus.RUNNING,
                            run.runnerId(),
                            run.requestedBy(),
                            run.requestedAt(),
                            startedAt,
                            null,
                            null,
                            null,
                            false,
                            run.commitSha(),
                            run.sourceRevision(),
                            run.cancelRequestedAt(),
                            run.cancelDeadlineAt(),
                            run.cancelAckToken(),
                            run.cancelAckAt(),
                            run.cancelAckResult()));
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
            return transition(
                    tenant,
                    id,
                    run -> new BuildRun(
                            run.id(),
                            run.tenant(),
                            run.configId(),
                            run.buildNo(),
                            status,
                            run.runnerId(),
                            run.requestedBy(),
                            run.requestedAt(),
                            run.startedAt(),
                            finishedAt,
                            exitCode,
                            failureReason,
                            logTruncated,
                            commitSha,
                            sourceRevision,
                            run.cancelRequestedAt(),
                            run.cancelDeadlineAt(),
                            run.cancelAckToken(),
                            run.cancelAckAt(),
                            run.cancelAckResult()));
        }

        private boolean transition(TenantId tenant, UUID id, UnaryOperator<BuildRun> change) {
            BuildRun run = rows.get(id);
            if (run == null || !run.tenant().equals(tenant) || run.isTerminal()) {
                return false;
            }
            rows.put(id, change.apply(run));
            return true;
        }
    }

    @Test
    void anAutomaticStartComparesTheLastSucceededCommitAndAManualStartNeverDoes() {
        World world = new World();
        world.configs.row = Configs.newCommitOnlyConfig();
        String built = "0123456789abcdef0123456789abcdef01234567";
        world.seedSucceeded(built);
        BuildRunController controller = world.controller();

        controller.start(OPERATOR, CONFIG.toString(), null);
        assertNull(
                world.gateway.opened.getFirst().expectedCommit(),
                "an operator asking for a run is not a timer to be suppressed");

        world.start.startFromHook(TENANT, CONFIG, NOW);
        assertEquals(built, world.gateway.opened.get(1).expectedCommit(), "the webhook door carries the history");

        world.start.startFromCron(TENANT, CONFIG, NOW);
        assertEquals(built, world.gateway.opened.get(2).expectedCommit(), "the timer carries the same commit");
    }

    @Test
    void aConfigurationWithoutTheFilterNeverSendsAnExpectedCommit() {
        World world = new World();
        world.seedSucceeded("0123456789abcdef0123456789abcdef01234567");

        world.start.startFromHook(TENANT, CONFIG, NOW);

        assertNull(
                world.gateway.opened.getFirst().expectedCommit(),
                "the comparison only exists for configurations that asked for it");
    }

    @Test
    void aSkippedEndMarksTheRunUpToDateWithTheCommitItFound() {
        World world = new World();
        BuildRunController controller = world.controller();
        var accepted = controller.start(OPERATOR, CONFIG.toString(), null);

        String sha = "0123456789abcdef0123456789abcdef01234567";
        world.gateway.openedListeners.getFirst().ended(null, null, false, sha, null, true);

        BuildRun run = world.runs.find(TENANT, runId(accepted)).orElseThrow();
        assertEquals(BuildRunStatus.UP_TO_DATE, run.status(), "nothing ran and nothing failed");
        assertEquals(sha, run.commitSha(), "the history names the commit it found already built");
        assertNull(run.exitCode());
        assertNull(run.failureReason());
    }

    @Test
    void aCloneFailureKeepsNoCommitBecauseNothingWasCheckedOut() {
        World world = new World();
        BuildRunController controller = world.controller();
        var accepted = controller.start(OPERATOR, CONFIG.toString(), null);

        world.gateway.openedListeners.getFirst().ended(null, "GIT_FAILED", false, null, null, false);

        BuildRun run = world.runs.find(TENANT, runId(accepted)).orElseThrow();
        assertEquals(BuildRunStatus.FAILED, run.status());
        assertNull(run.commitSha(), "a clone that never finished has no commit to name");
    }

    @Test
    void aContainerConfigurationSendsTheDockerFrameAndNeverTheShellOne() {
        World world = new World();
        world.configs.row = Configs.dockerConfig();
        BuildRunController controller = world.controller();

        var accepted = controller.start(OPERATOR, CONFIG.toString(), new StartRun(null, null));

        assertTrue(world.gateway.opened.isEmpty(), "a container build has no command to send");
        assertEquals(1, world.gateway.dockerOpened.size());
        DockerBuildOpen open = world.gateway.dockerOpened.getFirst();
        assertEquals(runId(accepted).toString(), open.requestId());
        assertEquals("docker/Dockerfile", open.dockerfile());
        assertEquals("team/widget:1.2", open.imageTag());
        assertEquals("ops", open.auth().username(), "the clone still needs the repository credential");
        assertEquals(
                BuildRunStatus.RUNNING,
                world.runs.find(TENANT, runId(accepted)).orElseThrow().status());
    }

    @Test
    void aPushResolvesTheRegistryItsTagNamesAndCarriesOneCredential() {
        World world = new World();
        world.configs.row = Configs.dockerPushConfig();
        BuildRunController controller = world.controller();

        controller.start(OPERATOR, CONFIG.toString(), new StartRun(null, true));

        DockerBuildOpen open = world.gateway.dockerOpened.getFirst();
        assertEquals("registry.example.com", open.pushRegistryHost(), "the host comes from the tag, not a field");
        assertEquals("robot", open.pushAuth().username());
        assertEquals("push-token", open.pushAuth().secret());
    }

    @Test
    void aPushOfAShellBuildOrAnUnknownRegistryIsRefusedBeforeAnyRow() {
        World world = new World();
        BuildRunController controller = world.controller();
        assertThrows(
                IllegalArgumentException.class,
                () -> controller.start(OPERATOR, CONFIG.toString(), new StartRun(null, true)));
        assertTrue(world.runs.rows.isEmpty(), "a start refused at the boundary is not a queued row");

        world.configs.row = Configs.dockerPushConfig();
        world.registries.knownHost = "other.example.com";
        assertThrows(
                DockerRegistryNotFoundException.class,
                () -> controller.start(OPERATOR, CONFIG.toString(), new StartRun(null, true)));
        assertTrue(world.runs.rows.isEmpty());
    }

    @Test
    void theHistoryListsRunsNewestFirstAndCappedWithoutTranscripts() {
        World world = new World();
        BuildRunController controller = world.controller();
        controller.start(OPERATOR, CONFIG.toString(), null);
        controller.start(OPERATOR, CONFIG.toString(), null);

        var runs = controller.runs(OPERATOR, CONFIG.toString(), 1, 1);

        assertEquals(1, runs.records().size(), "the size is the caller's page size");
        assertEquals(2, runs.records().getFirst().buildNo(), "newest first: the history is read backwards");
        assertEquals(BuildRunStatus.RUNNING.name(), runs.records().getFirst().status());
        assertEquals(OPERATOR.id(), runs.records().getFirst().requestedBy());
    }

    @Test
    void theHistoryOfAnUnknownConfigurationAnswersTheMissingConfiguration() {
        World world = new World();
        assertThrows(
                BuildConfigNotFoundException.class,
                () -> world.controller().runs(OPERATOR, UUID.randomUUID().toString(), 1, 50));
    }

    @Test
    void aReleaseOfASucceededRunWritesTheRowAndAnswersItsId() {
        World world = new World();
        BuildRun run = world.seedSucceeded("0123456789abcdef0123456789abcdef01234567");
        BuildRunController controller = world.controller();

        var accepted = controller.release(
                OPERATOR,
                CONFIG.toString(),
                run.id().toString(),
                new StartRelease(List.of(new Target(TARGET.id().value(), "files", "apps/widget", true)), null, null));

        UUID releaseId =
                Objects.requireNonNull(accepted.getBody(), "the 202 body").releaseId();
        assertEquals(202, accepted.getStatusCode().value());
        assertEquals(1, world.releases.batches.size());
        assertEquals(1, world.releaseDriver.dispatched.size());
        assertEquals(releaseId, world.releaseDriver.dispatched.getFirst().id());
        AuditEvent event = world.audit.events.getLast();
        assertEquals("build.release.start", event.action());
        assertEquals("release/" + releaseId, event.target());

        ReleaseView view =
                controller.releaseView(OPERATOR, CONFIG.toString(), run.id().toString(), releaseId.toString());
        assertEquals(releaseId, view.id());
        assertEquals("RUNNING", view.status());
        assertEquals(1, view.targetCount());
        assertEquals(0, view.succeededCount());
        assertEquals(1, view.targets().size());
        assertEquals("apps/widget", view.targets().getFirst().targetPath());
        assertEquals(TARGET.id().value(), view.targets().getFirst().agentId());
        assertEquals(OPERATOR.id(), view.requestedBy());
    }

    @Test
    void aReleaseOfARunThatDidNotSucceedIsRefusedBeforeAnyRow() {
        World world = new World();
        BuildRun running = world.runs.createQueued(TENANT, UUID.randomUUID(), CONFIG, RUNNER.id(), "owner-1", NOW);
        BuildRunController controller = world.controller();

        var refused = assertThrows(
                BuildReleaseRefusedException.class,
                () -> controller.release(
                        OPERATOR,
                        CONFIG.toString(),
                        running.id().toString(),
                        new StartRelease(
                                List.of(new Target(TARGET.id().value(), "files", "apps", false)), null, null)));

        assertEquals(Reason.NOT_SUCCEEDED, refused.reason());
        assertTrue(world.releases.batches.isEmpty());
        assertTrue(world.releaseDriver.dispatched.isEmpty());
    }

    @Test
    void aSecondReleaseOfOneRunIsRefusedWhileTheFirstIsStillRunning() {
        World world = new World();
        BuildRun run = world.seedSucceeded(null);
        BuildRunController controller = world.controller();
        StartRelease body =
                new StartRelease(List.of(new Target(TARGET.id().value(), "files", "apps", false)), null, null);

        controller.release(OPERATOR, CONFIG.toString(), run.id().toString(), body);
        var refused = assertThrows(
                BuildReleaseRefusedException.class,
                () -> controller.release(OPERATOR, CONFIG.toString(), run.id().toString(), body));

        assertEquals(Reason.ALREADY_RUNNING, refused.reason());
        assertEquals(1, world.releases.batches.size());
    }

    @Test
    void aReleaseIsAddressedThroughItsOwnRun() {
        World world = new World();
        BuildRun first = world.seedSucceeded(null);
        BuildRun second = world.seedSucceeded(null);
        BuildRunController controller = world.controller();
        UUID releaseId = Objects.requireNonNull(controller
                        .release(
                                OPERATOR,
                                CONFIG.toString(),
                                first.id().toString(),
                                new StartRelease(
                                        List.of(new Target(TARGET.id().value(), "files", "apps", false)), null, null))
                        .getBody())
                .releaseId();

        assertThrows(
                BuildReleaseNotFoundException.class,
                () -> controller.releaseView(
                        OPERATOR, CONFIG.toString(), second.id().toString(), releaseId.toString()));
    }

    @Test
    void theReleaseStepsCarryTheCursorAndTheMachine() {
        World world = new World();
        BuildRun run = world.seedSucceeded(null);
        UUID batchId = UUID.randomUUID();
        BuildRelease target = new BuildRelease(
                UUID.randomUUID(),
                batchId,
                TENANT,
                CONFIG,
                run.id(),
                BuildReleaseStatus.RUNNING,
                TARGET.id(),
                "files",
                "apps/widget",
                false,
                null,
                null,
                "op-1",
                NOW,
                null,
                null,
                0,
                0,
                null,
                null);
        BuildReleaseBatch batch = new BuildReleaseBatch(
                batchId,
                TENANT,
                CONFIG,
                run.id(),
                BuildReleaseBatchStatus.RUNNING,
                1,
                0,
                0,
                null,
                null,
                "op-1",
                NOW,
                null,
                0,
                0,
                null,
                null);
        assertTrue(world.releases.createRunning(batch, List.of(target)));
        world.steps.append(
                TENANT,
                batchId,
                null,
                BuildReleaseStepKind.PULL,
                BuildReleaseStepStatus.SUCCEEDED,
                "manifest.txt (9 bytes)",
                NOW);
        world.steps.append(
                TENANT,
                batchId,
                target.id(),
                BuildReleaseStepKind.PUSH,
                BuildReleaseStepStatus.SUCCEEDED,
                "artifact-0-app.jar (3 bytes)",
                NOW.plusSeconds(1));

        BuildRunController controller = world.controller();
        List<ReleaseStepView> views = controller.releaseSteps(
                OPERATOR, CONFIG.toString(), run.id().toString(), batchId.toString(), null, 0, 200);

        assertEquals(2, views.size());
        assertNull(views.getFirst().agentId(), "the shared pull names no machine");
        assertEquals("manifest.txt (9 bytes)", views.getFirst().detail());
        assertEquals(TARGET.id().value(), views.get(1).agentId());
        assertEquals("files", views.get(1).rootId());
        assertEquals("apps/widget", views.get(1).targetPath());
        assertEquals("PUSH", views.get(1).step());
        assertEquals(BuildReleaseStepStatus.SUCCEEDED.name(), views.get(1).status());

        List<ReleaseStepView> after = controller.releaseSteps(
                OPERATOR,
                CONFIG.toString(),
                run.id().toString(),
                batchId.toString(),
                target.id().toString(),
                views.getFirst().sequence(),
                200);
        assertEquals(1, after.size(), "the target filter and the cursor are combined, not alternatives");
        assertThrows(
                BuildReleaseNotFoundException.class,
                () -> controller.releaseSteps(
                        OPERATOR, CONFIG.toString(), UUID.randomUUID().toString(), batchId.toString(), null, 0, 200),
                "another run's address is the missing read");
    }

    @Test
    void theConfigurationReleaseHistoryIsTheRollbackPicker() {
        World world = new World();
        BuildRun run = world.seedSucceeded(null);
        UUID batchId = UUID.randomUUID();
        BuildRelease target = new BuildRelease(
                UUID.randomUUID(),
                batchId,
                TENANT,
                CONFIG,
                run.id(),
                BuildReleaseStatus.SUCCEEDED,
                TARGET.id(),
                "files",
                "apps/widget",
                false,
                null,
                null,
                "op-1",
                NOW,
                NOW,
                NOW.plusSeconds(5),
                1,
                3,
                null,
                null);
        BuildReleaseBatch batch = new BuildReleaseBatch(
                batchId,
                TENANT,
                CONFIG,
                run.id(),
                BuildReleaseBatchStatus.SUCCEEDED,
                1,
                1,
                0,
                null,
                null,
                "op-1",
                NOW,
                NOW.plusSeconds(5),
                1,
                3,
                null,
                null);
        assertTrue(world.releases.createRunning(batch, List.of(target)));

        var history = new BuildReleaseController(world.listReleases).releases(OPERATOR, CONFIG.toString(), 1, 5);

        assertEquals(1, history.records().size());
        assertEquals(1, history.records().getFirst().succeededCount());
        assertEquals(run.id(), history.records().getFirst().runId());
        assertEquals(1, history.records().getFirst().targets().size());
    }

    /** The tenant's registry rows: one host answers when a test asks for it. */
    private static final class Registries implements DockerRegistryStore {

        private String knownHost = "registry.example.com";

        @Override
        public List<DockerRegistry> list(TenantId tenant) {
            return List.of();
        }

        @Override
        public Optional<DockerRegistry> find(TenantId tenant, UUID id) {
            return Optional.empty();
        }

        @Override
        public Optional<DockerRegistry> findByHost(TenantId tenant, String host) {
            if (!knownHost.equals(host)) {
                return Optional.empty();
            }
            return Optional.of(new DockerRegistry(
                    UUID.randomUUID(), TENANT, host, "robot", new SealedSecret("sealed-push", 1), "owner-1", NOW));
        }

        @Override
        public void create(DockerRegistry registry) {}

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return false;
        }
    }

    private static final class RegistryCipher implements DockerRegistryCipher {

        @Override
        public SealedSecret seal(DockerRegistryCredentials credentials) {
            throw new UnsupportedOperationException("a start opens an envelope, it never seals one");
        }

        @Override
        public DockerRegistryCredentials open(SealedSecret sealed) {
            return new DockerRegistryCredentials("robot", "push-token");
        }
    }

    private static final class Gateway implements BuildGateway {

        private final Runs runs;
        AgentRecord runner = RUNNER;
        boolean failOpen;
        boolean failCancel;
        final List<BuildOpen> opened = new ArrayList<>();
        final List<BuildListener> openedListeners = new ArrayList<>();
        final List<DockerBuildOpen> dockerOpened = new ArrayList<>();
        final List<String> cancelled = new ArrayList<>();
        final List<CancelFrame> cancelFrames = new ArrayList<>();
        final List<BuildLogChunk> chunks = new ArrayList<>();
        long after = -1;
        int limit = -1;

        private Gateway(Runs runs) {
            this.runs = runs;
        }

        @Override
        public AgentRecord chooseRunner(TenantId tenant, String requestedRunnerId, RepositoryKind kind) {
            if (runner == null) {
                throw new BuildRunnerUnavailableException(
                        BuildRunnerUnavailableException.Reason.NO_RUNNER, "no runner is connected");
            }
            return runner;
        }

        @Override
        public void openSvn(AgentRecord runner, SvnBuildOpen request, BuildListener listener) {
            if (failOpen) {
                throw new AgentUnreachableException("runner closed mid-request");
            }
            openedSvn.add(request);
        }

        @Override
        public SvnInfoResult readSvnRevision(AgentRecord runner, SvnInfoRequest request) {
            throw new UnsupportedOperationException("the controller tests never poll");
        }

        final List<SvnBuildOpen> openedSvn = new ArrayList<>();

        @Override
        public void openDocker(AgentRecord runner, DockerBuildOpen request, BuildListener listener) {
            dockerOpened.add(request);
            if (failOpen) {
                throw new AgentUnreachableException("runner closed mid-request");
            }
            openedDockerListeners.add(listener);
        }

        final List<BuildListener> openedDockerListeners = new ArrayList<>();

        @Override
        public void open(AgentRecord runner, BuildOpen request, BuildListener listener) {
            if (failOpen) {
                throw new AgentUnreachableException("runner closed mid-request");
            }
            opened.add(request);
            openedListeners.add(listener);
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
            if (failCancel) {
                throw new AgentUnreachableException("runner closed mid-request");
            }
            cancelled.add(requestId);
            cancelFrames.add(new CancelFrame(requestId, runId, stageRunId, attempt, ackToken, ackRequired));
        }

        @Override
        public List<BuildLogChunk> chunks(String requestId, long after, int limit) {
            this.after = after;
            this.limit = limit;
            return List.copyOf(chunks);
        }
    }

    /** The correlated cancellation frame the use case sent: one run, one attempt, one token to answer. */
    record CancelFrame(
            String requestId, String runId, String stageRunId, int attempt, String ackToken, boolean ackRequired) {}

    static final class Audit implements AuditRecorder {

        final List<AuditEvent> events = new ArrayList<>();
        boolean fail;

        long cancels() {
            return events.stream()
                    .filter(event -> "build.cancel".equals(event.action()))
                    .count();
        }

        @Override
        public void append(AuditEvent event) {
            if (fail) {
                throw new IllegalStateException("the chain refused the row");
            }
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }

    /** The release rows with the one-running-batch-per-run claim the adapter's unique index encodes. */
    static final class Steps implements BuildReleaseStepStore {

        final List<BuildReleaseStep> rows = new ArrayList<>();
        private long sequence;

        @Override
        public void append(
                TenantId tenant,
                UUID batchId,
                UUID targetId,
                BuildReleaseStepKind kind,
                BuildReleaseStepStatus status,
                String detail,
                Instant occurredAt) {
            rows.add(new BuildReleaseStep(++sequence, tenant, batchId, targetId, kind, status, detail, occurredAt));
        }

        @Override
        public List<BuildReleaseStep> read(
                TenantId tenant, UUID batchId, UUID targetId, long afterSequence, int limit) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.batchId().equals(batchId))
                    .filter(row -> targetId == null || targetId.equals(row.targetId()))
                    .filter(row -> row.sequence() > afterSequence)
                    .limit(limit)
                    .toList();
        }
    }

    static final class Releases implements BuildReleaseStore {

        final Map<UUID, BuildReleaseBatch> batches = new LinkedHashMap<>();
        final Map<UUID, BuildRelease> targets = new LinkedHashMap<>();

        @Override
        public boolean createRunning(BuildReleaseBatch batch, List<BuildRelease> rows) {
            if (findRunningForRun(batch.tenant(), batch.runId()).isPresent()) {
                return false;
            }
            batches.put(batch.id(), batch);
            for (BuildRelease row : rows) {
                targets.put(row.id(), row);
            }
            return true;
        }

        @Override
        public Optional<BuildReleaseBatch> findBatch(TenantId tenant, UUID batchId) {
            return Optional.ofNullable(batches.get(batchId))
                    .filter(row -> row.tenant().equals(tenant));
        }

        @Override
        public Optional<BuildReleaseBatch> findRunningForRun(TenantId tenant, UUID runId) {
            return batches.values().stream()
                    .filter(row -> row.tenant().equals(tenant))
                    .filter(row -> row.runId().equals(runId) && row.status() == BuildReleaseBatchStatus.RUNNING)
                    .findFirst();
        }

        private final Set<UUID> cancelledBatches = new HashSet<>();

        @Override
        public boolean requestCancel(TenantId tenant, UUID batchId, Instant requestedAt) {
            BuildReleaseBatch found = batches.get(batchId);
            if (found == null
                    || !found.tenant().equals(tenant)
                    || found.status().isTerminal()) {
                return false;
            }
            return cancelledBatches.add(batchId);
        }

        @Override
        public boolean cancelRequested(TenantId tenant, UUID batchId) {
            BuildReleaseBatch found = batches.get(batchId);
            return found != null && found.tenant().equals(tenant) && cancelledBatches.contains(batchId);
        }

        @Override
        public List<BuildReleaseBatch> recentForRun(TenantId tenant, UUID runId, int limit) {
            return batches.values().stream()
                    .filter(row -> row.tenant().equals(tenant) && row.runId().equals(runId))
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<BuildReleaseBatch> recentForConfig(TenantId tenant, UUID configId, int limit) {
            return batches.values().stream()
                    .filter(row -> row.tenant().equals(tenant) && row.configId().equals(configId))
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<BuildRelease> targets(TenantId tenant, UUID batchId) {
            return targets.values().stream()
                    .filter(row -> row.tenant().equals(tenant) && row.batchId().equals(batchId))
                    .toList();
        }

        @Override
        public Optional<BuildRelease> findTarget(TenantId tenant, UUID targetId) {
            return Optional.ofNullable(targets.get(targetId))
                    .filter(row -> row.tenant().equals(tenant));
        }

        @Override
        public boolean startTarget(TenantId tenant, UUID targetId, Instant startedAt) {
            return false;
        }

        @Override
        public boolean finishTarget(
                TenantId tenant,
                UUID targetId,
                BuildReleaseStatus status,
                int artifactCount,
                long artifactBytes,
                String failureReason,
                String failureDetail,
                Instant finishedAt) {
            return false;
        }

        @Override
        public boolean finishBatch(
                TenantId tenant,
                UUID batchId,
                BuildReleaseBatchStatus status,
                int succeededCount,
                int failedCount,
                int artifactCount,
                long artifactBytes,
                String failureReason,
                String failureDetail,
                Instant finishedAt) {
            return false;
        }
    }

    /** Records what the start route handed to the orchestration; the shipping itself is measured elsewhere. */
    static final class ReleaseDriver implements BuildReleaseDriver {

        final List<BuildReleaseBatch> dispatched = new ArrayList<>();
        final List<List<BuildRelease>> targets = new ArrayList<>();

        @Override
        public void dispatch(BuildReleaseBatch batch, List<BuildRelease> rows, Principal caller) {
            dispatched.add(batch);
            targets.add(List.copyOf(rows));
        }
    }

    /** The fleet read the release start performs: one dispatchable machine. */
    static final class Agents implements AgentStore {

        @Override
        public void save(AgentRecord agent) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return TARGET.id().equals(id) && TENANT.equals(tenant) ? Optional.of(TARGET) : Optional.empty();
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return List.of();
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            return List.of();
        }

        @Override
        public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {}

        @Override
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            return false;
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            return Optional.empty();
        }
    }

    /** No scripts: a release without pre/post ids never reads this store. */
    static final class Scripts implements ScriptStore {

        @Override
        public PageResult<Script> page(
                TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
            return PageSlices.of(List.of(), script -> scope.allows(script.id(), script.createdBy(), callerId), request);
        }

        /** Not a port method: this is the double's own list, the one {@link #page} slices. */
        public List<Script> list(TenantId tenant) {
            return List.of();
        }

        @Override
        public Optional<Script> find(TenantId tenant, UUID id) {
            return Optional.empty();
        }

        @Override
        public Optional<Script> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public void create(Script script) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean update(Script script, Instant expectedUpdatedAt) {
            return false;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return false;
        }
    }
}
