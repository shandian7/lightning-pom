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
package com.lightningpom.pipeline.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseFileRollbackState;
import com.lightningpom.core.build.BuildReleaseRollback;
import com.lightningpom.core.build.BuildReleaseRollbackStatus;
import com.lightningpom.core.build.BuildReleaseRollbackStore;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.core.port.FileDeleteGateway;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseFile;
import com.lightningpom.pipeline.core.build.BuildReleaseFileAction;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStep;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.port.ReleaseFilePusher;
import com.lightningpom.protocol.ErrorCode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The undo itself: what it puts back, what it removes, and what it does when one file cannot go back.
 *
 * <p>The use case was tested for whether a rollback may be filed; this drives the driver that actually
 * touches machines. The order is the release's own reversed, a failure only fails its file, and a target
 * whose every file went back counts as one succeeded target.
 */
class BuildReleaseRollbackRunnerTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-17T09:00:00Z");
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final UnitOfWork DIRECT = new UnitOfWork() {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    };

    @Test
    void aReplacedFileIsPushedBackAndACreatedFileIsRemovedInReverseOrder(@TempDir Path dir) throws Exception {
        World world = new World(dir);
        UUID batchId = UUID.randomUUID();
        AgentId agent = AgentId.random();
        UUID targetId = UUID.randomUUID();
        world.releases.targets.add(targetRow(batchId, targetId, agent));
        Path backup = Files.writeString(dir.resolve("backup"), "old bytes");
        world.captured.rows.add(replaced(batchId, targetId, "apps/replaced.txt", backup));
        world.captured.rows.add(created(batchId, targetId, "apps/created.txt"));

        world.runner.undo(world.running(batchId, 1), OPERATOR);

        assertEquals(
                List.of("delete:apps/created.txt", "push:apps/replaced.txt"),
                world.timeline,
                "the undo is the release reversed: the file created last is removed before the replaced one is restored");
        assertEquals(
                BuildReleaseFileRollbackState.ROLLED_BACK,
                world.captured.rows.getFirst().rollbackState());
        assertEquals(
                BuildReleaseFileRollbackState.ROLLED_BACK,
                world.captured.rows.get(1).rollbackState());
        assertEquals(BuildReleaseRollbackStatus.SUCCEEDED, world.rollbacks.finished.status());
        assertEquals(1, world.rollbacks.finished.succeededCount());
    }

    @Test
    void aSubsetRollbackDoesNotTouchTheOtherTarget(@TempDir Path dir) {
        World world = new World(dir);
        UUID batchId = UUID.randomUUID();
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        world.releases.targets.add(targetRow(batchId, firstId, AgentId.random()));
        world.releases.targets.add(targetRow(batchId, secondId, AgentId.random()));
        world.captured.rows.add(created(batchId, firstId, "apps/one.txt"));
        world.captured.rows.add(created(batchId, secondId, "apps/two.txt"));

        world.runner.undo(world.running(batchId, 1), OPERATOR);

        assertEquals(List.of("delete:apps/one.txt"), world.timeline);
        assertEquals(BuildReleaseRollbackStatus.SUCCEEDED, world.rollbacks.finished.status());
        assertEquals(1, world.rollbacks.finished.succeededCount());
        assertEquals(0, world.rollbacks.finished.failedCount());
    }

    @Test
    void aRollbackWithoutATargetMappingFailsClosed(@TempDir Path dir) {
        World world = new World(dir);
        UUID batchId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        world.releases.targets.add(targetRow(batchId, targetId, AgentId.random()));
        world.captured.rows.add(created(batchId, targetId, "apps/one.txt"));
        BuildReleaseRollback running = world.running(batchId, 1);
        world.rollbacks.targets.remove(running.id());

        world.runner.undo(running, OPERATOR);

        assertTrue(world.timeline.isEmpty());
        assertEquals(BuildReleaseRollbackStatus.FAILED, world.rollbacks.finished.status());
        assertEquals("TARGETS_MISSING", world.rollbacks.finished.failureReason());
    }

    @Test
    void oneTargetThatCannotGoBackLeavesTheOtherSucceededAndTheRollbackPartial(@TempDir Path dir) throws Exception {
        World world = new World(dir);
        UUID batchId = UUID.randomUUID();
        AgentId first = AgentId.random();
        AgentId second = AgentId.random();
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        world.releases.targets.add(targetRow(batchId, firstId, first));
        world.releases.targets.add(targetRow(batchId, secondId, second));
        world.captured.rows.add(created(batchId, firstId, "apps/one.txt"));
        world.captured.rows.add(created(batchId, secondId, "apps/two.txt"));
        world.deletes.refuse = "apps/one.txt";

        world.runner.undo(world.running(batchId, 2), OPERATOR);

        assertEquals(BuildReleaseRollbackStatus.PARTIAL, world.rollbacks.finished.status());
        assertEquals(1, world.rollbacks.finished.succeededCount());
        assertEquals(1, world.rollbacks.finished.failedCount());
        assertEquals(
                BuildReleaseFileRollbackState.ROLLBACK_FAILED,
                world.captured.rows.stream()
                        .filter(row -> row.relativePath().equals("apps/one.txt"))
                        .findFirst()
                        .orElseThrow()
                        .rollbackState());
    }

    @Test
    void aBackupThatIsNoLongerThereFailsItsFileRatherThanReportingSuccess(@TempDir Path dir) throws Exception {
        World world = new World(dir);
        UUID batchId = UUID.randomUUID();
        AgentId agent = AgentId.random();
        UUID targetId = UUID.randomUUID();
        world.releases.targets.add(targetRow(batchId, targetId, agent));
        world.captured.rows.add(replaced(batchId, targetId, "apps/gone.txt", dir.resolve("missing")));

        world.runner.undo(world.running(batchId, 1), OPERATOR);

        assertEquals(BuildReleaseRollbackStatus.FAILED, world.rollbacks.finished.status());
        assertEquals(0, world.rollbacks.finished.succeededCount());
        assertTrue(world.timeline.isEmpty(), "nothing was pushed or removed");
    }

    private static BuildRelease targetRow(UUID batchId, UUID targetId, AgentId agent) {
        return new BuildRelease(
                targetId,
                batchId,
                TENANT,
                UUID.randomUUID(),
                UUID.randomUUID(),
                BuildReleaseStatus.SUCCEEDED,
                agent,
                "root",
                "deploy",
                true,
                null,
                null,
                "operator-1",
                NOW,
                NOW,
                NOW,
                1,
                3L,
                null,
                null);
    }

    private static BuildReleaseFile created(UUID batchId, UUID targetId, String path) {
        return new BuildReleaseFile(
                UUID.randomUUID(),
                TENANT,
                batchId,
                targetId,
                path,
                BuildReleaseFileAction.CREATED,
                null,
                0L,
                null,
                BuildReleaseFileRollbackState.PENDING,
                NOW,
                null);
    }

    private static BuildReleaseFile replaced(UUID batchId, UUID targetId, String path, Path backup) {
        return new BuildReleaseFile(
                UUID.randomUUID(),
                TENANT,
                batchId,
                targetId,
                path,
                BuildReleaseFileAction.REPLACED,
                "a".repeat(64),
                9L,
                backup.toString(),
                BuildReleaseFileRollbackState.PENDING,
                NOW,
                null);
    }

    @Test
    void aDispatchAfterCloseEndsTheRollbackInsteadOfThrowing(@TempDir Path dir) {
        World world = new World(dir);
        BuildReleaseRollback running = world.running(UUID.randomUUID(), 1);
        world.rollbacks.finished = running;

        world.runner.close();
        world.runner.dispatch(running, OPERATOR);

        assertEquals(BuildReleaseRollbackStatus.FAILED, world.rollbacks.finished.status());
        assertEquals(
                "ROLLBACK_NOT_STARTED",
                world.rollbacks.finished.failureReason(),
                "the terminal says the platform refused to start, not that a target did");
        assertEquals(
                world.rollbacks.finished.targetCount(),
                world.rollbacks.finished.failedCount(),
                "every target is accounted for, and none of them was put back");
    }

    private static final class World {
        final Releases releases = new Releases();
        final CapturedFiles captured = new CapturedFiles();
        final Rollbacks rollbacks = new Rollbacks();
        final Backups backups = new Backups();
        final Steps steps = new Steps();
        final Agents agents = new Agents();
        final Push push = new Push();
        final Deletes deletes = new Deletes();
        final Audit audit = new Audit();
        final Ledger ledger = new Ledger();
        final List<String> timeline = new ArrayList<>();
        final BuildReleaseRollbackRunner runner;

        World(Path dir) {
            push.timeline = timeline;
            deletes.timeline = timeline;
            runner = new BuildReleaseRollbackRunner(
                    releases,
                    captured,
                    rollbacks,
                    backups,
                    steps,
                    push,
                    deletes,
                    agents,
                    audit,
                    DIRECT,
                    Clock.systemUTC());
        }

        BuildReleaseRollback running(UUID batchId, int targets) {
            BuildReleaseRollback running = new BuildReleaseRollback(
                    UUID.randomUUID(),
                    TENANT,
                    batchId,
                    BuildReleaseRollbackStatus.RUNNING,
                    targets,
                    0,
                    0,
                    "operator-1",
                    NOW,
                    null,
                    null,
                    null);
            rollbacks.targets.put(
                    running.id(),
                    releases.targets.stream()
                            .filter(target -> target.batchId().equals(batchId))
                            .limit(targets)
                            .map(BuildRelease::id)
                            .toList());
            return running;
        }
    }

    private static final class Releases implements BuildReleaseStore {
        final List<BuildRelease> targets = new ArrayList<>();

        @Override
        public List<BuildRelease> targets(TenantId tenant, UUID batchId) {
            return targets.stream().filter(row -> row.batchId().equals(batchId)).toList();
        }

        @Override
        public boolean createRunning(BuildReleaseBatch batch, List<BuildRelease> rows) {
            return true;
        }

        @Override
        public Optional<BuildReleaseBatch> findBatch(TenantId tenant, UUID batchId) {
            return Optional.empty();
        }

        @Override
        public Optional<BuildReleaseBatch> findRunningForRun(TenantId tenant, UUID runId) {
            return Optional.empty();
        }

        @Override
        public boolean requestCancel(TenantId tenant, UUID batchId, Instant requestedAt) {
            return false;
        }

        @Override
        public boolean cancelRequested(TenantId tenant, UUID batchId) {
            return false;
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
        public Optional<BuildRelease> findTarget(TenantId tenant, UUID targetId) {
            return targets.stream().filter(row -> row.id().equals(targetId)).findFirst();
        }

        @Override
        public boolean startTarget(TenantId tenant, UUID targetId, Instant startedAt) {
            return true;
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
            return true;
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
            return true;
        }
    }

    private static final class CapturedFiles implements BuildReleaseFileStore {
        final List<BuildReleaseFile> rows = new ArrayList<>();

        @Override
        public void capture(BuildReleaseFile file) {
            rows.add(file);
        }

        @Override
        public List<BuildReleaseFile> forBatch(TenantId tenant, UUID batchId) {
            return rows.stream().filter(row -> row.batchId().equals(batchId)).toList();
        }

        @Override
        public List<BuildReleaseFile> forTarget(TenantId tenant, UUID batchId, UUID targetId) {
            return forBatch(tenant, batchId).stream()
                    .filter(row -> row.targetId().equals(targetId))
                    .toList();
        }

        @Override
        public List<BuildReleaseFile> forTenant(TenantId tenant) {
            return rows;
        }

        @Override
        public boolean markRollback(
                TenantId tenant,
                UUID batchId,
                UUID targetId,
                String relativePath,
                BuildReleaseFileRollbackState state,
                Instant at) {
            for (int index = 0; index < rows.size(); index++) {
                BuildReleaseFile row = rows.get(index);
                if (row.batchId().equals(batchId)
                        && row.targetId().equals(targetId)
                        && row.relativePath().equals(relativePath)
                        && row.rollbackState() == BuildReleaseFileRollbackState.PENDING) {
                    rows.set(
                            index,
                            new BuildReleaseFile(
                                    row.id(),
                                    row.tenant(),
                                    row.batchId(),
                                    row.targetId(),
                                    row.relativePath(),
                                    row.action(),
                                    row.oldSha256(),
                                    row.oldSizeBytes(),
                                    row.backupPath(),
                                    state,
                                    row.capturedAt(),
                                    at));
                    return true;
                }
            }
            return false;
        }

        @Override
        public int clear(TenantId tenant, UUID batchId, Instant now) {
            int before = rows.size();
            rows.removeIf(row -> row.batchId().equals(batchId));
            return before - rows.size();
        }
    }

    private static final class Rollbacks implements BuildReleaseRollbackStore {
        BuildReleaseRollback finished;
        final Map<UUID, List<UUID>> targets = new HashMap<>();

        @Override
        public boolean createRunning(BuildReleaseRollback rollback, List<UUID> targetIds) {
            targets.put(rollback.id(), List.copyOf(targetIds));
            return true;
        }

        @Override
        public List<UUID> targetIds(TenantId tenant, UUID rollbackId) {
            return targets.getOrDefault(rollbackId, List.of());
        }

        @Override
        public Optional<BuildReleaseRollback> find(TenantId tenant, UUID rollbackId) {
            return Optional.ofNullable(finished);
        }

        @Override
        public List<BuildReleaseRollback> recentForBatch(TenantId tenant, UUID batchId, int limit) {
            return finished == null ? List.of() : List.of(finished);
        }

        @Override
        public boolean finish(
                TenantId tenant,
                UUID rollbackId,
                BuildReleaseRollbackStatus status,
                int succeededCount,
                int failedCount,
                String failureReason,
                String failureDetail,
                Instant finishedAt) {
            finished = new BuildReleaseRollback(
                    rollbackId,
                    tenant,
                    UUID.randomUUID(),
                    status,
                    Math.max(1, succeededCount + failedCount),
                    succeededCount,
                    failedCount,
                    "operator-1",
                    NOW,
                    finishedAt,
                    failureReason,
                    failureDetail);
            return true;
        }
    }

    private static final class Backups implements ReleaseBackupStore {
        @Override
        public Path groundFor(UUID releaseId, UUID targetId, String relativePath) {
            return Path.of("/tmp").resolve(relativePath);
        }

        @Override
        public String referenceFor(UUID releaseId, UUID targetId, String relativePath) {
            return relativePath;
        }

        @Override
        public Path resolve(String reference) {
            return Path.of(reference);
        }

        @Override
        public boolean hasRoomFor(long bytes) {
            return true;
        }

        @Override
        public void discardRelease(UUID releaseId) {}
    }

    private static final class Steps implements BuildReleaseStepStore {
        final List<String> rows = new ArrayList<>();

        @Override
        public void append(
                TenantId tenant,
                UUID batchId,
                UUID targetId,
                BuildReleaseStepKind kind,
                BuildReleaseStepStatus status,
                String detail,
                Instant occurredAt) {
            rows.add(kind + ":" + detail);
        }

        @Override
        public List<BuildReleaseStep> read(
                TenantId tenant, UUID batchId, UUID targetId, long afterSequence, int limit) {
            return List.of();
        }
    }

    private static final class Agents implements AgentStore {
        @Override
        public void save(AgentRecord agent) {}

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return Optional.of(new AgentRecord(
                    id, tenant, "machine-" + id.value(), "00", "1.0", NOW, NOW, null, SubjectKind.AGENT));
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
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {}

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {}

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            return false;
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            return Optional.empty();
        }
    }

    private static final class Push implements ReleaseFilePusher {
        List<String> timeline;
        final Map<String, byte[]> sent = new LinkedHashMap<>();

        @Override
        public void push(
                Principal caller,
                TenantId tenant,
                AgentId agent,
                UUID transferId,
                String rootId,
                String relativePath,
                long sizeBytes,
                String sha256Hex,
                boolean replaceExisting,
                Instant now,
                byte[] content) {
            sent.put(relativePath, content);
            timeline.add("push:" + relativePath);
        }
    }

    private static final class Deletes implements FileDeleteGateway {
        List<String> timeline;
        String refuse;
        final List<String> removed = new ArrayList<>();

        @Override
        public void delete(AgentRecord agent, FileDelete delete) {
            if (delete.relativePath().equals(refuse)) {
                throw new FileTransferRejectedException(
                        ErrorCode.INVALID_REQUEST, "the path is not one this agent will touch");
            }
            removed.add(delete.relativePath());
            timeline.add("delete:" + delete.relativePath());
        }
    }

    private static final class Audit implements AuditRecorder {
        final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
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

    private static final class Ledger implements TransferLedger {
        @Override
        public void opened(Transfer transfer) {}

        @Override
        public boolean finished(
                TenantId tenant,
                String transferId,
                State state,
                long bytesTransferred,
                Verified verified,
                String detail,
                Instant at) {
            return true;
        }

        @Override
        public Optional<Transfer> find(TenantId tenant, String transferId) {
            return Optional.empty();
        }

        @Override
        public Optional<Transfer> findById(String transferId) {
            return Optional.empty();
        }

        @Override
        public boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at) {
            return false;
        }

        @Override
        public Optional<String> cancelRequested(TenantId tenant, String transferId) {
            return Optional.empty();
        }

        @Override
        public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
            return List.of();
        }

        @Override
        public boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
            return true;
        }

        @Override
        public int collect(Instant now, Duration keep) {
            return 0;
        }
    }
}
