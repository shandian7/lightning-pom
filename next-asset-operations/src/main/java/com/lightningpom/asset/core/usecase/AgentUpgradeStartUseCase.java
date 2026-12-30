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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.asset.core.agent.AgentUpgradeRecord;
import com.lightningpom.asset.core.agent.AgentUpgradeStatus;
import com.lightningpom.asset.core.agent.AgentUpgradeStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.AgentUpgradeGateway;
import com.lightningpom.core.port.AgentUpgradePackageSource;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradePhase;
import com.lightningpom.protocol.AgentUpgradeReport;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Drives one prechecked upgrade: offer, push, wait for STAGED, then apply. */
public final class AgentUpgradeStartUseCase {

    public static final Action ACTION = Action.REVOKE_AGENT;
    public static final String VERB = "agent.upgrade.start";

    /**
     * How long one attempt holds the driving lease. The attempt is an offer, a package push and an apply,
     * and the push alone can take minutes - so the lease is longer than the slowest step it covers, and a
     * holder that dies takes that long to be replaced.
     */
    public static final long LEASE_MILLIS = 10 * 60 * 1000L;

    private final AgentStore agents;
    private final AgentUpgradeStore upgrades;
    private final AgentUpgradePackageSource packages;
    private final TenantStore tenants;
    private final PlatformAdminStore platformAdmins;
    private final AgentUpgradeGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter gaps;

    public AgentUpgradeStartUseCase(
            AgentStore agents,
            AgentUpgradeStore upgrades,
            AgentUpgradePackageSource packages,
            TenantStore tenants,
            PlatformAdminStore platformAdmins,
            AgentUpgradeGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter gaps) {
        this.agents = agents;
        this.upgrades = upgrades;
        this.packages = packages;
        this.tenants = tenants;
        this.platformAdmins = platformAdmins;
        this.gateway = gateway;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.gaps = gaps;
    }

    public AgentUpgradeRecord start(Principal caller, TenantId tenant, String upgradeId, Instant now) {
        // Same shape as precheck: the caller's own tenant answers first, and a miss opens the
        // platform-admin gate before the tenant roster is swept. The drive then continues scoped to the
        // record's own tenant - its transitions and its audit line land in the machine's tenant chain.
        AgentUpgradeRecord record = upgrades.find(tenant, upgradeId).orElseGet(() -> {
            RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
            return resolveAcrossTenants(upgradeId);
        });
        TenantId recordTenant = record.tenant();
        if (recordTenant.equals(tenant)) {
            RoleBasedAuthorizer.require(caller, ACTION, recordTenant);
            RoleBasedAuthorizer.requireRow(
                    caller,
                    ACTION,
                    ResourceType.AGENT,
                    recordTenant,
                    record.agentId().value(),
                    null);
        }
        if (record.status() != AgentUpgradeStatus.PRECHECKED) {
            throw new IllegalStateException("this upgrade is " + record.status() + ", not PRECHECKED");
        }
        // One row is one attempt, and an attempt drives an agent through minutes of work. Taking the
        // lease first is what makes a second driver refuse rather than push the package a second time.
        String owner = "control-plane:" + caller.id();
        if (!upgrades.claim(
                recordTenant, upgradeId, AgentUpgradeStatus.PRECHECKED, owner, now, now.plusMillis(LEASE_MILLIS))) {
            throw new IllegalStateException("this upgrade is already being driven by another request");
        }
        // The attempt is on record before the agent is touched: a drive that dies half way leaves the
        // chain saying someone tried, which is the fact an operator needs.
        auditAttempt(caller, recordTenant, record, upgradeId, now);
        try {
            return drive(recordTenant, record, upgradeId, now);
        } finally {
            // The lease is released whatever happened, so a failed attempt can be started again rather
            // than sitting locked until it expires.
            upgrades.release(recordTenant, upgradeId, owner, now);
        }
    }

    private AgentUpgradeRecord drive(TenantId recordTenant, AgentUpgradeRecord record, String upgradeId, Instant now) {
        AgentRecord agent = agents.findById(recordTenant, record.agentId())
                .orElseThrow(() -> new AgentNotFoundException("no such agent in this tenant"));
        Package pkg = readPackage(record);
        String transferId = UUID.randomUUID().toString();
        var offer = packages.offer(upgradeId, transferId, record.toVersion(), pkg.bytes(), pkg.signature());
        // Every way this attempt can fail has to leave the ledger saying so. A row that stays PRECHECKED
        // after a failed drive reads as "nothing happened", which is both a lie and an invitation to
        // start the same attempt again - the silent retry the design forbids.
        AgentUpgradeOfferAck offered = offerOrRecord(agent, offer, recordTenant, record, upgradeId, now);
        if (!offered.accepted()) {
            fail(recordTenant, record, upgradeId, "the agent refused the offer: " + offered.reason(), now);
            throw new IllegalStateException("the agent refused the offer: " + offered.reason());
        }
        pushOrRecord(agent, offer, pkg, recordTenant, record, upgradeId, now);
        move(recordTenant, upgradeId, AgentUpgradeStatus.PRECHECKED, AgentUpgradeStatus.STAGED, "", now);
        AgentUpgradeApplyAck applied = applyOrRecord(record, recordTenant, upgradeId, agent, now);
        AgentUpgradeStatus next = applied.accepted() ? AgentUpgradeStatus.APPLYING : AgentUpgradeStatus.FAILED;
        move(recordTenant, upgradeId, AgentUpgradeStatus.STAGED, next, applied.reason(), now);
        if (!applied.accepted()) {
            throw new IllegalStateException("the agent refused to apply: " + applied.reason());
        }
        return upgrades.find(recordTenant, upgradeId).orElseThrow();
    }

    /** Reads the configured package once and insists its digest is still the prechecked one. */
    private Package readPackage(AgentUpgradeRecord record) {
        byte[] bytes;
        byte[] signature;
        try {
            bytes = packages.bytes();
            signature = packages.signature();
            if (!packages.sha256Hex(bytes).equals(record.packageSha256())) {
                throw new IllegalStateException("the configured package changed since precheck");
            }
        } catch (IllegalStateException refused) {
            throw refused;
        } catch (Exception failed) {
            throw new IllegalStateException("cannot read the signed package: " + failed.getMessage());
        }
        return new Package(bytes, signature);
    }

    private AgentUpgradeOfferAck offerOrRecord(
            AgentRecord agent,
            AgentUpgradeOffer offer,
            TenantId recordTenant,
            AgentUpgradeRecord record,
            String upgradeId,
            Instant now) {
        try {
            return gateway.offer(agent, offer);
        } catch (RuntimeException failed) {
            fail(recordTenant, record, upgradeId, "the agent could not be reached: " + failed.getMessage(), now);
            return Failures.rethrow(failed);
        }
    }

    private void pushOrRecord(
            AgentRecord agent,
            AgentUpgradeOffer offer,
            Package pkg,
            TenantId recordTenant,
            AgentUpgradeRecord record,
            String upgradeId,
            Instant now) {
        AgentUpgradeReport staged;
        try {
            staged = gateway.push(agent, offer, pkg.bytes());
        } catch (RuntimeException failed) {
            fail(recordTenant, record, upgradeId, "the package could not be pushed: " + failed.getMessage(), now);
            Failures.rethrow(failed);
            return;
        }
        if (staged.phase() != AgentUpgradePhase.STAGED) {
            fail(recordTenant, record, upgradeId, "the agent did not stage the package: " + staged.reason(), now);
            throw new IllegalStateException("the agent did not stage the package: " + staged.reason());
        }
    }

    private AgentUpgradeApplyAck applyOrRecord(
            AgentUpgradeRecord record, TenantId recordTenant, String upgradeId, AgentRecord agent, Instant now) {
        try {
            return gateway.apply(agent, upgradeId);
        } catch (RuntimeException failed) {
            // The row is already STAGED here. Re-read it before recording the failure: the attempt
            // snapshot is still PRECHECKED, and transitioning from that expected state would miss and
            // leave the ledger stuck in STAGED forever.
            AgentUpgradeRecord current = upgrades.find(recordTenant, upgradeId).orElse(record);
            fail(recordTenant, current, upgradeId, "the agent could not be applied: " + failed.getMessage(), now);
            return Failures.rethrow(failed);
        }
    }

    private record Package(byte[] bytes, byte[] signature) {}

    /**
     * Moves the row and insists it moved. A transition that matched nothing means another writer got
     * there first, and carrying on would drive an agent against a ledger that says something else.
     */
    private void move(
            TenantId tenant,
            String upgradeId,
            AgentUpgradeStatus expected,
            AgentUpgradeStatus next,
            String detail,
            Instant now) {
        if (!upgrades.transition(tenant, upgradeId, expected, next, detail, null, null, now)) {
            throw new IllegalStateException("this upgrade moved to another state while it was being driven");
        }
    }

    /**
     * Records the failure of an attempt: the row says FAILED, and the attempt is in the audit chain.
     *
     * <p>The audit line is written by {@link #auditAttempt} - once, when the attempt starts - because the
     * chain is append-only and a drive that never finished is exactly the thing an operator needs to find.
     * What changes here is only the ledger row.
     */
    private void fail(TenantId tenant, AgentUpgradeRecord record, String upgradeId, String reason, Instant now) {
        try {
            upgrades.transition(tenant, upgradeId, record.status(), AgentUpgradeStatus.FAILED, reason, null, null, now);
        } catch (RuntimeException bestEffortFailure) {
            // swallow: the ledger is already in a state this attempt cannot move it out of; the audit line was
            // written when the attempt started, so the attempt is still on record.

            System.getLogger(AgentUpgradeStartUseCase.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /**
     * Puts the attempt in the audit chain. Written when the attempt starts rather than when it ends, so
     * an attempt that dies mid-drive - a control plane that restarts, a network that drops - is still
     * there to be found. The chain is append-only, so a second line for the same attempt would be a
     * second fact; the outcome belongs in the ledger row, which is where the observer writes it.
     */
    private void auditAttempt(
            Principal caller, TenantId tenant, AgentUpgradeRecord record, String upgradeId, Instant now) {
        try {
            unitOfWork.run(() -> {
                audit.append(AuditEvent.of(
                        tenant,
                        caller.id(),
                        VERB,
                        AuditTargets.AGENT + record.agentId(),
                        AuditDetails.of("upgrade", upgradeId),
                        now));
                // The platform's own chain names the attempt rather than the machine, so an attempt can be
                // followed across tenants by its id alone.
                audit.append(AuditEvent.of(
                        TenantId.STANDALONE,
                        caller.id(),
                        VERB,
                        AuditTargets.SYSTEM_UPGRADE + upgradeId,
                        AuditDetails.of(
                                "upgrade", upgradeId, "agent", record.agentId().toString()),
                        now));
                return null;
            });
        } catch (RuntimeException failed) {
            gaps.record();
        }
    }

    private AgentUpgradeRecord resolveAcrossTenants(String upgradeId) {
        return FleetSweep.sweep(tenants)
                .map(tenant -> upgrades.find(tenant, upgradeId))
                .flatMap(Optional::stream)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no such upgrade"));
    }
}
