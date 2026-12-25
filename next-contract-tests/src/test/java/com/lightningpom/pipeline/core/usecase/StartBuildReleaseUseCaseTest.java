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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunNotFoundException;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.page.PageSlices;
import com.lightningpom.core.port.AgentNotDispatchableException;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RowScopeDeniedException;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseDriver;
import com.lightningpom.pipeline.core.build.BuildReleaseRefusedException;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The release request's own layer: every premise is checked before a row exists, the running claim is the
 * store's, and the driver is handed the batch and its targets only after both the rows and the start event are
 * written.
 *
 * <p>What is not here is the orchestration - the fan-out lives in the control plane's runner and is measured
 * there. This test is about what an operator's request is allowed to become.
 */
class StartBuildReleaseUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Instant NOW = Instant.parse("2026-11-15T09:00:00Z");
    private static final UUID REPOSITORY = UUID.randomUUID();
    private static final UUID CONFIG = UUID.randomUUID();
    private static final AgentId RUNNER = AgentId.random();
    private static final AgentId TARGET = AgentId.random();
    private static final AgentId TARGET_TWO = AgentId.random();
    private static final UnitOfWork DIRECT = new UnitOfWork() {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    };

    @Test
    void aSucceededRunBecomesARunningBatchAndTheDriverIsHandedIt() {
        Fixture fixture = new Fixture();
        Script pre = fixture.scripts.put();
        BuildRun run = fixture.succeededRun();

        BuildReleaseBatch batch = fixture.start(
                OPERATOR,
                CONFIG,
                run.id(),
                new StartBuildReleaseUseCase.Request(
                        List.of(new StartBuildReleaseUseCase.Target(TARGET.value(), "artifacts", "apps/widget", true)),
                        pre.id(),
                        null));

        assertEquals(BuildReleaseBatchStatus.RUNNING, batch.status());
        assertEquals(run.id(), batch.runId());
        assertEquals(1, batch.targetCount());
        assertEquals(OPERATOR.id(), batch.requestedBy());
        assertEquals(1, fixture.releases.batches.size());
        assertEquals(1, fixture.releases.targets.size());
        BuildRelease target = fixture.releases.targets.values().iterator().next();
        assertEquals(batch.id(), target.batchId());
        assertEquals(TARGET, target.targetAgentId());
        assertEquals("apps/widget", target.targetPath());
        assertTrue(target.replaceExisting());
        assertEquals(1, fixture.driver.dispatched.size());
        assertEquals(batch.id(), fixture.driver.dispatched.getFirst().id());
        assertEquals(1, fixture.driver.targets.getFirst().size());
        assertEquals(OPERATOR, fixture.driver.callers.getFirst());
        assertEquals(1, fixture.audit.events.size());
        AuditEvent event = fixture.audit.events.getFirst();
        assertEquals("build.release.start", event.action());
        assertEquals(OPERATOR.id(), event.actor());
        assertEquals("release/" + batch.id(), event.target());
        assertTrue(event.detail().contains("count=1"));
        assertTrue(event.detail().contains("runId=" + run.id()));
    }

    @Test
    void everyTargetBecomesItsOwnRowInTheSameBatch() {
        Fixture fixture = new Fixture();
        BuildRun run = fixture.succeededRun();

        BuildReleaseBatch batch = fixture.start(
                OPERATOR,
                CONFIG,
                run.id(),
                new StartBuildReleaseUseCase.Request(
                        List.of(
                                new StartBuildReleaseUseCase.Target(TARGET.value(), "artifacts", "apps/one", false),
                                new StartBuildReleaseUseCase.Target(TARGET_TWO.value(), "artifacts", "apps/two", true)),
                        null,
                        null));

        assertEquals(2, batch.targetCount());
        assertEquals(2, fixture.releases.targets.size());
        assertEquals(
                Set.of(TARGET, TARGET_TWO),
                fixture.releases.targets.values().stream()
                        .map(BuildRelease::targetAgentId)
                        .collect(Collectors.toSet()));
        assertEquals(2, fixture.driver.targets.getFirst().size());
    }

    @Test
    void aReleaseTargetOutsideTheCallersAgentScopeIsRefused() {
        Fixture fixture = new Fixture();
        BuildRun run = fixture.succeededRun();
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        scopes.put(ResourceType.AGENT, new ResolvedScope(false, false, Set.of(UUID.randomUUID())));
        PermissionContext.set(new PermissionSnapshot(
                RoleBasedAuthorizer.grantsOf(Role.OPERATOR), Set.of(), Set.of(), scopes, false, List.of()));

        try {
            assertThrows(
                    RowScopeDeniedException.class,
                    () -> fixture.start(
                            OPERATOR,
                            CONFIG,
                            run.id(),
                            new StartBuildReleaseUseCase.Request(
                                    List.of(new StartBuildReleaseUseCase.Target(
                                            TARGET.value(), "artifacts", "apps/widget", true)),
                                    null,
                                    null)));
            assertTrue(fixture.releases.targets.isEmpty(), "a target outside the scope must not create a row");
        } finally {
            PermissionContext.clear();
        }
    }

    @Test
    void aRunThatDidNotSucceedIsRefusedBeforeAnyRow() {
        Fixture fixture = new Fixture();
        BuildRun run = fixture.run(BuildRunStatus.FAILED);

        BuildReleaseRefusedException refused = assertThrows(
                BuildReleaseRefusedException.class,
                () -> fixture.start(
                        OPERATOR,
                        CONFIG,
                        run.id(),
                        new StartBuildReleaseUseCase.Request(
                                List.of(new StartBuildReleaseUseCase.Target(
                                        TARGET.value(), "artifacts", "apps", false)),
                                null,
                                null)));

        assertEquals(BuildReleaseRefusedException.Reason.NOT_SUCCEEDED, refused.reason());
        assertTrue(fixture.releases.batches.isEmpty());
        assertTrue(fixture.driver.dispatched.isEmpty());
        assertTrue(fixture.audit.events.isEmpty());
    }

    @Test
    void aRunOfAnotherConfigurationOrANonExistentOneAnswersTheMissingRun() {
        Fixture fixture = new Fixture();
        BuildRun foreign = fixture.runOf(UUID.randomUUID(), BuildRunStatus.SUCCEEDED);
        StartBuildReleaseUseCase.Request body = new StartBuildReleaseUseCase.Request(
                List.of(new StartBuildReleaseUseCase.Target(TARGET.value(), "artifacts", "apps", false)), null, null);

        assertThrows(
                BuildRunNotFoundException.class,
                () -> fixture.start(OPERATOR, CONFIG, foreign.id(), body),
                "the address is the configuration plus the run, and this run belongs to another configuration");
        assertThrows(BuildRunNotFoundException.class, () -> fixture.start(OPERATOR, CONFIG, UUID.randomUUID(), body));
        assertTrue(fixture.releases.batches.isEmpty());
    }

    @Test
    void anUnknownConfigurationAnswersTheMissingConfiguration() {
        Fixture fixture = new Fixture();
        BuildRun run = fixture.succeededRun();

        assertThrows(
                BuildConfigNotFoundException.class,
                () -> fixture.start(
                        OPERATOR,
                        UUID.randomUUID(),
                        run.id(),
                        new StartBuildReleaseUseCase.Request(
                                List.of(new StartBuildReleaseUseCase.Target(
                                        TARGET.value(), "artifacts", "apps", false)),
                                null,
                                null)));
    }

    @Test
    void aSecondReleaseOfTheSameRunIsRefusedWhileTheFirstIsRunning() {
        Fixture fixture = new Fixture();
        BuildRun run = fixture.succeededRun();
        StartBuildReleaseUseCase.Request body = new StartBuildReleaseUseCase.Request(
                List.of(new StartBuildReleaseUseCase.Target(TARGET.value(), "artifacts", "apps", false)), null, null);
        BuildReleaseBatch first = fixture.start(OPERATOR, CONFIG, run.id(), body);

        BuildReleaseRefusedException refused =
                assertThrows(BuildReleaseRefusedException.class, () -> fixture.start(OPERATOR, CONFIG, run.id(), body));

        assertEquals(BuildReleaseRefusedException.Reason.ALREADY_RUNNING, refused.reason());
        assertTrue(refused.getMessage().contains(first.id().toString()));
        assertEquals(1, fixture.releases.batches.size());
        assertEquals(1, fixture.driver.dispatched.size());
    }

    @Test
    void aRunnerRowIsNotAReleaseTargetAndAnUnknownOneIsUnreachable() {
        Fixture fixture = new Fixture();
        BuildRun run = fixture.succeededRun();
        fixture.agents.put(
                new AgentRecord(RUNNER, TENANT, "builder-1", "00", "1.0", NOW, NOW, null, SubjectKind.RUNNER));

        assertThrows(
                AgentNotDispatchableException.class,
                () -> fixture.start(
                        OPERATOR,
                        CONFIG,
                        run.id(),
                        new StartBuildReleaseUseCase.Request(
                                List.of(new StartBuildReleaseUseCase.Target(
                                        RUNNER.value(), "artifacts", "apps", false)),
                                null,
                                null)));
        assertThrows(
                AgentUnreachableException.class,
                () -> fixture.start(
                        OPERATOR,
                        CONFIG,
                        run.id(),
                        new StartBuildReleaseUseCase.Request(
                                List.of(new StartBuildReleaseUseCase.Target(
                                        AgentId.random().value(), "artifacts", "apps", false)),
                                null,
                                null)));
        assertTrue(fixture.releases.batches.isEmpty());
    }

    @Test
    void aNamedScriptMustExistBeforeTheRowIsWritten() {
        Fixture fixture = new Fixture();
        BuildRun run = fixture.succeededRun();

        assertThrows(
                ScriptNotFoundException.class,
                () -> fixture.start(
                        OPERATOR,
                        CONFIG,
                        run.id(),
                        new StartBuildReleaseUseCase.Request(
                                List.of(new StartBuildReleaseUseCase.Target(
                                        TARGET.value(), "artifacts", "apps", false)),
                                UUID.randomUUID(),
                                null)));
        assertTrue(fixture.releases.batches.isEmpty());
    }

    @Test
    void aPathLeavingTheRootIsTheCallersRequestToFix() {
        Fixture fixture = new Fixture();
        BuildRun run = fixture.succeededRun();

        for (String path : List.of("/etc", "../outside", "apps/../etc", "apps/", "")) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> fixture.start(
                            OPERATOR,
                            CONFIG,
                            run.id(),
                            new StartBuildReleaseUseCase.Request(
                                    List.of(new StartBuildReleaseUseCase.Target(
                                            TARGET.value(), "artifacts", path, false)),
                                    null,
                                    null)),
                    "path '" + path + "' must be refused by the record, not sent to the agent");
        }
        assertTrue(fixture.releases.batches.isEmpty());
        assertTrue(fixture.driver.dispatched.isEmpty());
    }

    @Test
    void theSamePlaceCannotBeNamedTwice() {
        Fixture fixture = new Fixture();
        BuildRun run = fixture.succeededRun();

        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.start(
                        OPERATOR,
                        CONFIG,
                        run.id(),
                        new StartBuildReleaseUseCase.Request(
                                List.of(
                                        new StartBuildReleaseUseCase.Target(
                                                TARGET.value(), "artifacts", "apps/widget", false),
                                        new StartBuildReleaseUseCase.Target(
                                                TARGET.value(), "artifacts", "apps/widget", true)),
                                null,
                                null)));
        assertTrue(fixture.releases.batches.isEmpty());
    }

    @Test
    void anEmptyTargetListIsRefusedBeforeAnyLookup() {
        Fixture fixture = new Fixture();

        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.start(
                        OPERATOR,
                        CONFIG,
                        UUID.randomUUID(),
                        new StartBuildReleaseUseCase.Request(List.of(), null, null)));
        assertTrue(fixture.releases.batches.isEmpty());
    }

    @Test
    void aRolledBackStartEventIsCountedAsAGapAndTheReleaseStillDispatches() {
        Fixture fixture = new Fixture();
        fixture.audit.fail = true;
        BuildRun run = fixture.succeededRun();

        BuildReleaseBatch batch = fixture.start(
                OPERATOR,
                CONFIG,
                run.id(),
                new StartBuildReleaseUseCase.Request(
                        List.of(new StartBuildReleaseUseCase.Target(TARGET.value(), "artifacts", "apps", false)),
                        null,
                        null));

        assertEquals(1, fixture.gaps.count(), "the chain cannot see a row that was never appended");
        assertEquals(1, fixture.driver.dispatched.size());
        assertEquals(batch.id(), fixture.driver.dispatched.getFirst().id());
    }

    /** One case's world: the stores, the recorder, the driver and the use case wired as production does. */
    private static final class Fixture {

        final Configs configs = new Configs();
        final Runs runs = new Runs();
        final Releases releases = new Releases();
        final Agents agents = new Agents();
        final Scripts scripts = new Scripts();
        final com.lightningpom.pipeline.client.ScriptStore scriptsPort =
                com.lightningpom.contract.support.ContractAdapters.scriptStore(scripts);
        final Driver driver = new Driver();
        final Audit audit = new Audit();
        final AuditGapCounter gaps = new AuditGapCounter();
        final StartBuildReleaseUseCase useCase =
                new StartBuildReleaseUseCase(configs, runs, releases, agents, scriptsPort, driver, audit, DIRECT, gaps);

        Fixture() {
            agents.put(new AgentRecord(TARGET, TENANT, "web-01", "00", "1.0", NOW, NOW, null, SubjectKind.AGENT));
            agents.put(new AgentRecord(TARGET_TWO, TENANT, "web-02", "00", "1.0", NOW, NOW, null, SubjectKind.AGENT));
        }

        BuildReleaseBatch start(Principal caller, UUID configId, UUID runId, StartBuildReleaseUseCase.Request request) {
            return useCase.start(caller, TENANT, configId, runId, request, NOW);
        }

        BuildRun succeededRun() {
            return run(BuildRunStatus.SUCCEEDED);
        }

        BuildRun run(BuildRunStatus status) {
            return runOf(CONFIG, status);
        }

        BuildRun runOf(UUID configId, BuildRunStatus status) {
            BuildRun run = new BuildRun(
                    UUID.randomUUID(),
                    TENANT,
                    configId,
                    1,
                    status,
                    RUNNER,
                    "owner-1",
                    NOW.minusSeconds(60),
                    NOW.minusSeconds(59),
                    status.isTerminal() ? NOW.minusSeconds(10) : null,
                    status == BuildRunStatus.SUCCEEDED ? 0 : null,
                    status == BuildRunStatus.FAILED ? "GIT_FAILED" : null,
                    false,
                    status == BuildRunStatus.SUCCEEDED ? "0123456789abcdef0123456789abcdef01234567" : null);
            runs.rows.put(run.id(), run);
            return run;
        }
    }

    private static final class Configs implements BuildConfigStore {

        @Override
        public List<BuildConfig> list(TenantId tenant) {
            return List.of(config());
        }

        @Override
        public Optional<BuildConfig> find(TenantId tenant, UUID id) {
            return CONFIG.equals(id) ? Optional.of(config()) : Optional.empty();
        }

        @Override
        public Optional<BuildConfig> findById(UUID id) {
            return CONFIG.equals(id) ? Optional.of(config()) : Optional.empty();
        }

        @Override
        public Optional<BuildConfig> findByName(TenantId tenant, String name) {
            return Optional.empty();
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

        private static BuildConfig config() {
            return new BuildConfig(
                    CONFIG,
                    TENANT,
                    "widget",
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
    }

    private static final class Runs implements BuildRunStore {

        final Map<UUID, BuildRun> rows = new LinkedHashMap<>();

        @Override
        public BuildRun createQueued(
                TenantId tenant, UUID id, UUID configId, AgentId runnerId, String requestedBy, Instant requestedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<BuildRun> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id)).filter(run -> run.tenant().equals(tenant));
        }

        @Override
        public List<BuildRun> recent(TenantId tenant, UUID configId, int limit) {
            return List.of();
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
            return false;
        }
    }

    private static final class Releases implements BuildReleaseStore {

        final Map<UUID, BuildReleaseBatch> batches = new LinkedHashMap<>();
        final Map<UUID, BuildRelease> targets = new LinkedHashMap<>();

        @Override
        public boolean createRunning(BuildReleaseBatch batch, List<BuildRelease> rows) {
            if (batches.values().stream()
                    .anyMatch(row ->
                            row.runId().equals(batch.runId()) && row.status() == BuildReleaseBatchStatus.RUNNING)) {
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
            return List.of();
        }

        @Override
        public List<BuildReleaseBatch> recentForConfig(TenantId tenant, UUID configId, int limit) {
            return List.of();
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

    private static final class Agents implements AgentStore {

        private final Map<AgentId, AgentRecord> rows = new LinkedHashMap<>();

        void put(AgentRecord agent) {
            rows.put(agent.id(), agent);
        }

        @Override
        public void save(AgentRecord agent) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return Optional.ofNullable(rows.get(id))
                    .filter(agent -> agent.tenant().equals(tenant));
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

    private static final class Scripts implements ScriptStore {

        private final Map<UUID, Script> rows = new LinkedHashMap<>();

        Script put() {
            Script script = new Script(
                    UUID.randomUUID(),
                    TENANT,
                    "deploy",
                    "",
                    "echo ok",
                    "",
                    NOW,
                    "owner-1",
                    NOW,
                    "owner-1",
                    ScriptKind.SHELL);
            rows.put(script.id(), script);
            return script;
        }

        @Override
        public PageResult<Script> page(
                TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
            return PageSlices.of(
                    list(tenant), script -> scope.allows(script.id(), script.createdBy(), callerId), request);
        }

        /** Not a port method: this is the double's own list, the one {@link #page} slices. */
        public List<Script> list(TenantId tenant) {
            return List.copyOf(rows.values());
        }

        @Override
        public Optional<Script> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id))
                    .filter(script -> script.tenant().equals(tenant));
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

    private static final class Driver implements BuildReleaseDriver {

        final List<BuildReleaseBatch> dispatched = new ArrayList<>();
        final List<List<BuildRelease>> targets = new ArrayList<>();
        final List<Principal> callers = new ArrayList<>();

        @Override
        public void dispatch(BuildReleaseBatch batch, List<BuildRelease> rows, Principal caller) {
            dispatched.add(batch);
            targets.add(List.copyOf(rows));
            callers.add(caller);
        }
    }

    private static final class Audit implements AuditRecorder {

        final List<AuditEvent> events = new ArrayList<>();
        boolean fail;

        @Override
        public void append(AuditEvent event) {
            if (fail) {
                throw new IllegalStateException("the chain is unavailable");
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
}
