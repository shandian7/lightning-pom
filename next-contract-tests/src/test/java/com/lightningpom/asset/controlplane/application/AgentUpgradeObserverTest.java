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
package com.lightningpom.asset.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.client.UpgradeJobService;
import com.lightningpom.asset.core.agent.AgentUpgradeRecord;
import com.lightningpom.asset.core.agent.AgentUpgradeStatus;
import com.lightningpom.asset.core.agent.AgentUpgradeStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UpgradeStage;
import com.lightningpom.core.system.UpgradeTarget;
import com.lightningpom.protocol.AgentUpgradePhase;
import com.lightningpom.protocol.AgentUpgradeProgress;
import com.lightningpom.protocol.AgentUpgradeReport;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The observer's three jobs: put the attempt in both chains, record the terminal state, and
 * leave a terminal attempt alone.
 *
 * <p>This class had no test at all, which is why the three things it gets wrong - the platform chain's
 * target, the missing terminal line, and a terminal attempt being overwritten - stayed wrong.
 */
class AgentUpgradeObserverTest {

    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");
    private static final TenantId TENANT = new TenantId(UUID.randomUUID());

    private final AgentId agentId = new AgentId(UUID.randomUUID());
    private final List<AuditEvent> audited = new ArrayList<>();
    private final InMemoryUpgrades upgrades = new InMemoryUpgrades();
    private final InMemoryJobs jobs = new InMemoryJobs();

    private AgentUpgradeObserver observer() {
        return new AgentUpgradeObserver(
                (tenant, id) -> Optional.empty(),
                upgrades,
                jobs,
                new UpgradeJobService() {
                    private final com.lightningpom.system.controlplane.application.UpgradeJobService delegate =
                            new com.lightningpom.system.controlplane.application.UpgradeJobService(
                                    jobs, null, Clock.systemUTC());

                    @Override
                    public void startAgentJob(
                            Principal caller,
                            String tenantId,
                            String agentId,
                            UUID jobId,
                            String fromVersion,
                            String toVersion,
                            String packageName,
                            String packageSha256) {
                        delegate.startAgentJob(
                                caller, tenantId, agentId, jobId, fromVersion, toVersion, packageName, packageSha256);
                    }

                    @Override
                    public void advance(UUID jobId, UpgradeStage stage, int percent, String detail) {
                        delegate.advance(jobId, stage, percent, detail);
                    }
                },
                new AuditRecorder() {
                    @Override
                    public void append(AuditEvent event) {
                        audited.add(event);
                    }

                    @Override
                    public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
                        return List.of();
                    }

                    @Override
                    public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
                        return List.of();
                    }
                },
                new UnitOfWork() {
                    @Override
                    public <T> T run(Supplier<T> work) {
                        return work.get();
                    }
                },
                Clock.systemUTC());
    }

    private AgentRecord agent() {
        return new AgentRecord(agentId, TENANT, "edge-1", "aa", "1.0.0", NOW, NOW, null, SubjectKind.AGENT);
    }

    private AgentUpgradeRecord row(AgentUpgradeStatus status, String toVersion) {
        AgentUpgradeRecord record = new AgentUpgradeRecord(
                TENANT,
                "up-1",
                agentId,
                "agent-9.9.9.tar.gz",
                "1.0.0",
                toVersion,
                "a".repeat(64),
                status,
                "",
                null,
                null,
                "owner-1",
                NOW,
                NOW);
        upgrades.create(record);
        return record;
    }

    /** The job shell's own store, in memory: the progress fold is what this test is about. */
    private static final class InMemoryJobs implements UpgradeJobStore {
        private final Map<UUID, UpgradeJob> rows = new HashMap<>();

        @Override
        public UpgradeJob find(UUID id) {
            return rows.get(id);
        }

        @Override
        public List<UpgradeJob> list(String target, String tenantId, int limit) {
            return rows.values().stream().limit(limit).toList();
        }

        @Override
        public void record(UpgradeJob job) {
            rows.put(job.id(), job);
        }
    }

    @Test
    void progressFoldsIntoTheJobShellKeyedByTheAttemptId() {
        UUID attempt = UUID.randomUUID();
        upgrades.create(new AgentUpgradeRecord(
                TENANT,
                attempt.toString(),
                agentId,
                "agent-9.9.9.tar.gz",
                "1.0.0",
                "9.9.9",
                "a".repeat(64),
                AgentUpgradeStatus.PRECHECKED,
                "",
                null,
                null,
                "owner-1",
                NOW,
                NOW));

        observer()
                .progress(
                        agent(),
                        new AgentUpgradeProgress(attempt.toString(), "STAGED", 70, "verified against the anchor"));

        UpgradeJobStore.UpgradeJob job = jobs.find(attempt);
        assertEquals(UpgradeTarget.AGENT, job.target());
        assertEquals(UpgradeStage.STAGED, job.stage());
        assertEquals(70, job.percent());
        assertEquals(TENANT.toString(), job.tenantId());
        assertEquals(agentId.value().toString(), job.agentId());
    }

    /**
     * The platform's chain names the attempt, not the machine. The attempt's id was only in the
     * audit detail, so the platform's trail could not be read by target and could not be reconciled with
     * the tenant's trail.
     */
    @Test
    void everyFactIsOnBothChainsWithTheRightTarget() {
        row(AgentUpgradeStatus.APPLYING, "9.9.9");

        observer().report(agent(), new AgentUpgradeReport("up-1", AgentUpgradePhase.ROLLED_BACK, "not alive"));

        assertEquals(2, audited.size(), "the machine's chain and the platform's chain");
        AuditEvent tenantLine = audited.getFirst();
        AuditEvent platformLine = audited.get(1);
        assertEquals(TENANT, tenantLine.tenant(), "the first line is on the machine's tenant");
        assertEquals(AuditTargets.AGENT + agentId, tenantLine.target(), "the tenant chain names the machine");
        assertEquals(TenantId.STANDALONE, platformLine.tenant(), "the second line is on the platform's own chain");
        assertEquals(
                AuditTargets.SYSTEM_UPGRADE + "up-1", platformLine.target(), "the platform chain names the attempt");
        assertEquals(AgentUpgradeObserver.VERB, platformLine.action());
    }

    /**
     * The success is a fact of its own. The attempt line says someone tried; the line that says
     * the machine came back on the new version is what an operator asks for separately.
     */
    @Test
    void theSuccessIsRecordedOnBothChains() {
        row(AgentUpgradeStatus.APPLYING, "9.9.9");

        observer().versionSeen(agent(), "9.9.9");

        assertEquals(
                AgentUpgradeStatus.SUCCEEDED,
                upgrades.find(TENANT, "up-1").orElseThrow().status());
        assertEquals(2, audited.size(), "the success is on both chains");
        assertTrue(
                audited.stream().allMatch(event -> event.action().equals(AgentUpgradeObserver.VERB)),
                "the success is its own line");
    }

    /**
     * A terminal attempt is not moved again. A machine that was still talking while it was being
     * rolled back could send a late report, and that report used to turn a success into a failure.
     */
    @Test
    void aTerminalAttemptIsNotMovedByALateReport() {
        row(AgentUpgradeStatus.SUCCEEDED, "9.9.9");

        observer().report(agent(), new AgentUpgradeReport("up-1", AgentUpgradePhase.ROLLED_BACK, "late report"));

        assertEquals(
                AgentUpgradeStatus.SUCCEEDED,
                upgrades.find(TENANT, "up-1").orElseThrow().status(),
                "a success is not overwritten by a late report");
        assertEquals(0, audited.size(), "nothing is appended for a report that changed nothing");
    }

    /** A report for an attempt that is not this machine's is not this machine's news. */
    @Test
    void aReportForAnotherMachineIsIgnored() {
        row(AgentUpgradeStatus.APPLYING, "9.9.9");

        observer().report(agent(), new AgentUpgradeReport("up-other", AgentUpgradePhase.ROLLED_BACK, "not mine"));

        assertEquals(
                AgentUpgradeStatus.APPLYING,
                upgrades.find(TENANT, "up-1").orElseThrow().status());
        assertEquals(0, audited.size());
    }

    private static final class InMemoryUpgrades implements AgentUpgradeStore {
        private final List<AgentUpgradeRecord> rows = new ArrayList<>();

        @Override
        public void create(AgentUpgradeRecord record) {
            rows.add(record);
        }

        @Override
        public boolean transition(
                TenantId tenant,
                String id,
                AgentUpgradeStatus expected,
                AgentUpgradeStatus next,
                String detail,
                String leaseOwner,
                Instant leaseExpiresAt,
                Instant now) {
            for (int index = 0; index < rows.size(); index++) {
                AgentUpgradeRecord row = rows.get(index);
                if (row.id().equals(id) && row.tenant().equals(tenant) && row.status() == expected) {
                    rows.set(
                            index,
                            new AgentUpgradeRecord(
                                    row.tenant(),
                                    row.id(),
                                    row.agentId(),
                                    row.packageName(),
                                    row.fromVersion(),
                                    row.toVersion(),
                                    row.packageSha256(),
                                    next,
                                    detail,
                                    row.leaseOwner(),
                                    row.leaseExpiresAt(),
                                    row.createdBy(),
                                    row.createdAt(),
                                    now));
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean claim(
                TenantId tenant, String id, AgentUpgradeStatus expected, String owner, Instant now, Instant until) {
            return false;
        }

        @Override
        public void release(TenantId tenant, String id, String owner, Instant now) {
            // not used here
        }

        @Override
        public Optional<AgentUpgradeRecord> find(TenantId tenant, String id) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.id().equals(id))
                    .findFirst();
        }

        @Override
        public List<AgentUpgradeRecord> listForAgent(TenantId tenant, AgentId agentId, int limit) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.agentId().equals(agentId))
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<AgentUpgradeRecord> listRecent(TenantId tenant, int limit) {
            return List.of();
        }

        @Override
        public List<AgentUpgradeRecord> listApplying(TenantId tenant, Instant olderThan) {
            return List.of();
        }
    }
}
