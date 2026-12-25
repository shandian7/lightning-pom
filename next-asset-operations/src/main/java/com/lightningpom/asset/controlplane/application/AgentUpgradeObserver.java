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

import com.lightningpom.asset.client.UpgradeJobService;
import com.lightningpom.asset.core.agent.AgentUpgradeRecord;
import com.lightningpom.asset.core.agent.AgentUpgradeStatus;
import com.lightningpom.asset.core.agent.AgentUpgradeStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.AgentUpgradeReports;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UpgradeStage;
import com.lightningpom.protocol.AgentUpgradePhase;
import com.lightningpom.protocol.AgentUpgradeProgress;
import com.lightningpom.protocol.AgentUpgradeReport;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Folds an agent's phase report into the ledger. The report arrives on whatever session the agent
 * has after the helper ran, so it is attributed by the session's own agent, never by a field in the frame.
 *
 * <p>Two chains carry every fact. The machine's own tenant chain says what happened to that machine, with
 * the target naming the machine - an operator reading one tenant's audit trail sees one fact about one
 * machine. The STANDALONE chain says what happened to the platform, with the target naming the attempt, so
 * the platform's own trail can be read across tenants and an attempt can be followed by its id alone. The
 * same id is in both, which is what lets the two be reconciled.
 *
 * <p>The chain is append-only, so the terminal state of an attempt gets its own line: "someone tried to
 * upgrade this machine" and "the machine came back on the new version" are different facts, and an
 * operator asks for the second one on its own.
 */
public final class AgentUpgradeObserver implements AgentUpgradeReports {

    public static final String VERB = "agent.upgrade.observe";

    /** The states an attempt does not leave. A report that arrives after one of them is noise. */
    private static final Set<AgentUpgradeStatus> TERMINAL =
            EnumSet.of(AgentUpgradeStatus.SUCCEEDED, AgentUpgradeStatus.FAILED, AgentUpgradeStatus.ROLLED_BACK);

    private final AgentStoreLookup agents;
    private final AgentUpgradeStore upgrades;
    private final UpgradeJobStore jobs;
    private final UpgradeJobService jobService;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final Clock clock;

    public interface AgentStoreLookup {
        Optional<AgentRecord> findById(TenantId tenant, AgentId id);
    }

    public AgentUpgradeObserver(
            AgentStoreLookup agents,
            AgentUpgradeStore upgrades,
            UpgradeJobStore jobs,
            UpgradeJobService jobService,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Clock clock) {
        this.agents = agents;
        this.upgrades = upgrades;
        this.jobs = jobs;
        this.jobService = jobService;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
    }

    @Override
    public void report(AgentRecord agent, AgentUpgradeReport report) {
        AgentUpgradeRecord row =
                upgrades.find(agent.tenant(), report.upgradeId()).orElse(null);
        if (row == null || !row.agentId().equals(agent.id())) {
            return;
        }
        // A terminal attempt is not moved again. The row is the attempt's state, and a late report from a
        // machine that was still talking while it was being rolled back must not turn a success into a
        // failure.
        if (TERMINAL.contains(row.status())) {
            return;
        }
        AgentUpgradeStatus next = report.phase() == AgentUpgradePhase.ROLLED_BACK
                ? AgentUpgradeStatus.ROLLED_BACK
                : report.phase() == AgentUpgradePhase.LOCAL_FAILED ? AgentUpgradeStatus.FAILED : row.status();
        if (next == row.status()) {
            return;
        }
        Instant now = clock.instant();
        boolean moved =
                upgrades.transition(agent.tenant(), row.id(), row.status(), next, report.reason(), null, null, now);
        if (!moved) {
            return;
        }
        append(agent, row, "outcome", next.name(), now);
    }

    @Override
    public void progress(AgentRecord agent, AgentUpgradeProgress progress) {
        AgentUpgradeRecord row =
                upgrades.find(agent.tenant(), progress.upgradeId()).orElse(null);
        if (row == null || !row.agentId().equals(agent.id())) {
            return;
        }
        UUID id = UUID.fromString(progress.upgradeId());
        if (jobs.find(id) == null) {
            jobService.startAgentJob(
                    null,
                    agent.tenant().toString(),
                    agent.id().value().toString(),
                    id,
                    row.fromVersion(),
                    row.toVersion(),
                    row.packageName(),
                    row.packageSha256());
        }
        UpgradeStage stage = stageOf(progress.stage());
        if (stage == null) {
            return;
        }
        jobService.advance(id, stage, progress.percent(), progress.detail());
    }

    @Override
    public void versionSeen(AgentRecord agent, String version) {
        if (version == null) {
            return;
        }
        for (AgentUpgradeRecord row : upgrades.listForAgent(agent.tenant(), agent.id(), 10)) {
            if (row.status() == AgentUpgradeStatus.APPLYING && row.toVersion().equals(version)) {
                Instant now = clock.instant();
                boolean moved = upgrades.transition(
                        agent.tenant(),
                        row.id(),
                        AgentUpgradeStatus.APPLYING,
                        AgentUpgradeStatus.SUCCEEDED,
                        "",
                        null,
                        null,
                        now);
                if (moved) {
                    // The success is a fact of its own: the attempt line says someone tried, this one says
                    // the machine came back on the new version.
                    append(agent, row, "outcome", AgentUpgradeStatus.SUCCEEDED.name(), now);
                }
            }
        }
    }

    /** The wire's stage names are the job's own; an unknown one is refused rather than guessed at. */
    private static UpgradeStage stageOf(String stage) {
        for (UpgradeStage candidate : UpgradeStage.values()) {
            if (candidate.name().equals(stage)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * One fact, two chains. The machine's tenant chain names the machine; the platform's chain names the
     * attempt, so the two can be reconciled by the upgrade id.
     */
    private void append(AgentRecord agent, AgentUpgradeRecord row, String key, String value, Instant now) {
        try {
            unitOfWork.run(() -> {
                audit.append(AuditEvent.of(
                        agent.tenant(),
                        "agent:" + agent.id(),
                        VERB,
                        AuditTargets.AGENT + agent.id(),
                        AuditDetails.of("upgrade", row.id(), key, value),
                        now));
                audit.append(AuditEvent.of(
                        TenantId.STANDALONE,
                        "agent:" + agent.id(),
                        VERB,
                        AuditTargets.SYSTEM_UPGRADE + row.id(),
                        AuditDetails.of("upgrade", row.id(), "agent", agent.id().toString(), key, value),
                        now));
                return null;
            });
        } catch (RuntimeException bestEffortFailure) {
            // swallow: the state is already in the ledger; a chain that could not take the line is a gap the
            // platform's own metrics count, not a reason to undo the state.

            System.getLogger(AgentUpgradeObserver.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
