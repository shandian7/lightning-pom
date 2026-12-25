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
package com.lightningpom.system.controlplane.application;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UpgradeStage;
import com.lightningpom.core.system.UpgradeTarget;
import com.lightningpom.system.controlplane.api.groups.UpgradeJobViewGroups.JobViewAudit;
import com.lightningpom.system.controlplane.api.groups.UpgradeJobViewGroups.JobViewBundle;
import com.lightningpom.system.controlplane.api.groups.UpgradeJobViewGroups.JobViewIdentity;
import com.lightningpom.system.controlplane.api.groups.UpgradeJobViewGroups.JobViewProgress;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The progress face of an upgrade (P2): create a job, move it through its stages, read it back.
 *
 * <p>Nothing here executes anything. The executor - the code that downloads, verifies, unpacks, swaps a
 * pointer and restarts - writes its stages through {@link #advance}, so the job is the one thing the UI
 * polls and the two ledgers stay the detail they always were.
 *
 * <p>Authorization follows the two powers the upgrade centre is built on: a platform job belongs to a
 * platform administrator, an agent job to the tenant that owns the machine (or to a platform administrator
 * sweeping the fleet). A caller asking for a target they cannot see gets an empty answer rather than a 404
 * that confirms the id exists.
 */
public final class UpgradeJobService {

    private final UpgradeJobStore jobs;
    private final PlatformAdminStore platformAdmins;
    private final Clock clock;

    public UpgradeJobService(UpgradeJobStore jobs, PlatformAdminStore platformAdmins, Clock clock) {
        this.jobs = jobs;
        this.platformAdmins = platformAdmins;
        this.clock = clock;
    }

    /** Opens a platform job in {@code PENDING}; the executor picks it up from there. */
    public JobView startPlatform(
            Principal caller, String fromVersion, String toVersion, String packageName, String packageSha256) {
        RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
        Instant now = clock.instant();
        UpgradeJobStore.UpgradeJob job = new UpgradeJobStore.UpgradeJob(
                UUID.randomUUID(),
                UpgradeTarget.PLATFORM,
                null,
                null,
                fromVersion,
                toVersion,
                UpgradeStage.PENDING,
                0,
                "",
                packageName,
                packageSha256,
                caller.id(),
                now,
                now);
        jobs.record(job);
        return view(job);
    }

    /**
     * Opens the agent job for an attempt that already exists in the ledger, using the attempt's own id as the
     * job's id - the one mapping that needs no extra column, because the ledger row and the job are the same
     * attempt.
     */
    public JobView startAgentJob(
            Principal caller,
            String tenantId,
            String agentId,
            UUID jobId,
            String fromVersion,
            String toVersion,
            String packageName,
            String packageSha256) {
        // A null caller is the observer folding a frame: the session that carried it was already authorized,
        // and inventing a principal here would only be a signature with no meaning.
        if (caller != null) {
            RoleBasedAuthorizer.require(caller, Action.REVOKE_AGENT, caller.tenant());
            if (!tenantId.equals(caller.tenant().toString()) && !platformAdmin(caller)) {
                throw new AuthorizationException("this upgrade job belongs to another tenant");
            }
        }
        Instant now = clock.instant();
        jobs.record(new UpgradeJobStore.UpgradeJob(
                jobId,
                UpgradeTarget.AGENT,
                tenantId,
                agentId,
                fromVersion,
                toVersion,
                UpgradeStage.DOWNLOADING,
                0,
                "",
                packageName,
                packageSha256,
                caller == null ? "system:agent-upgrade" : caller.id(),
                now,
                now));
        return view(jobs.find(jobId));
    }

    /**
     * Moves a job to a stage. The executor calls this; a stage that is not a real stage, or a percentage
     * outside 0..100, is a programming error rather than something to quietly clamp.
     */
    public JobView advance(UUID jobId, UpgradeStage stage, int percent, String detail) {
        UpgradeJobStore.UpgradeJob job = jobs.find(jobId);
        if (job == null) {
            throw new IllegalArgumentException("no upgrade job " + jobId);
        }
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("percent must be 0..100");
        }
        Instant now = clock.instant();
        UpgradeJobStore.UpgradeJob moved = new UpgradeJobStore.UpgradeJob(
                job.id(),
                job.target(),
                job.tenantId(),
                job.agentId(),
                job.fromVersion(),
                job.toVersion(),
                stage,
                percent,
                detail == null ? "" : detail,
                job.packageName(),
                job.packageSha256(),
                job.createdBy(),
                job.createdAt(),
                now);
        jobs.record(moved);
        return view(moved);
    }

    public List<JobView> list(Principal caller, String target, int limit) {
        boolean platform = UpgradeTarget.PLATFORM.name().equals(target);
        if (platform) {
            RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
            return jobs.list(UpgradeTarget.PLATFORM.name(), null, cap(limit)).stream()
                    .map(job -> view(job))
                    .toList();
        }
        RoleBasedAuthorizer.require(caller, Action.REVOKE_AGENT, caller.tenant());
        String tenant = platformAdmin(caller) ? null : caller.tenant().toString();
        return jobs.list(UpgradeTarget.AGENT.name(), tenant, cap(limit)).stream()
                .map(job -> view(job))
                .toList();
    }

    public JobView view(Principal caller, UUID jobId) {
        UpgradeJobStore.UpgradeJob job = jobs.find(jobId);
        if (job == null) {
            throw new IllegalArgumentException("no upgrade job " + jobId);
        }
        boolean platform = job.target() == UpgradeTarget.PLATFORM;
        if (platform) {
            RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
        } else {
            // Same power as list(): reading one agent job is the REVOKE_AGENT judgement, not a weaker check
            // because the answer came from an id in the path. A caller without the action is refused before
            // the tenant comparison, so the refusal does not confirm the id exists elsewhere.
            if (!platformAdmin(caller)) {
                RoleBasedAuthorizer.require(caller, Action.REVOKE_AGENT, caller.tenant());
                if (!job.tenantId().equals(caller.tenant().toString())) {
                    throw new AuthorizationException("this upgrade job belongs to another tenant");
                }
            }
        }
        return view(job);
    }

    private boolean platformAdmin(Principal caller) {
        return platformAdmins.exists(UUID.fromString(caller.id()));
    }

    JobView view(UUID jobId) {
        return view(jobs.find(jobId));
    }

    /** The store's own row, for the executor's health window (which watches the new process's report). */
    UpgradeJobStore.UpgradeJob job(UUID jobId) {
        return jobs.find(jobId);
    }

    private static int cap(int limit) {
        return Math.max(1, Math.min(limit, 200));
    }

    private static JobView view(UpgradeJobStore.UpgradeJob job) {
        return new JobView(
                job.id().toString(),
                job.target().name(),
                job.tenantId(),
                job.agentId(),
                job.fromVersion(),
                job.toVersion(),
                job.stage().name(),
                job.percent(),
                job.detail(),
                job.packageName(),
                job.packageSha256(),
                job.createdBy(),
                job.createdAt().toString(),
                job.updatedAt().toString(),
                job.stage().inFlight());
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    public record JobView(
            @JsonUnwrapped JobViewIdentity identity,
            @JsonUnwrapped JobViewProgress progress,
            @JsonUnwrapped JobViewBundle bundle,
            @JsonUnwrapped JobViewAudit audit) {
        public JobView(
                String id,
                String target,
                String tenantId,
                String agentId,
                String fromVersion,
                String toVersion,
                String stage,
                int percent,
                String detail,
                String packageName,
                String packageSha256,
                String createdBy,
                String createdAt,
                String updatedAt,
                boolean inFlight) {
            this(
                    new JobViewIdentity(id, target, tenantId, agentId),
                    new JobViewProgress(fromVersion, toVersion, stage, percent, detail),
                    new JobViewBundle(packageName, packageSha256),
                    new JobViewAudit(createdBy, createdAt, updatedAt, inFlight));
        }

        public String id() {
            return identity.id();
        }

        public String target() {
            return identity.target();
        }

        public String tenantId() {
            return identity.tenantId();
        }

        public String agentId() {
            return identity.agentId();
        }

        public String fromVersion() {
            return progress.fromVersion();
        }

        public String toVersion() {
            return progress.toVersion();
        }

        public String stage() {
            return progress.stage();
        }

        public int percent() {
            return progress.percent();
        }

        public String detail() {
            return progress.detail();
        }

        public String packageName() {
            return bundle.packageName();
        }

        public String packageSha256() {
            return bundle.packageSha256();
        }

        public String createdBy() {
            return audit.createdBy();
        }

        public String createdAt() {
            return audit.createdAt();
        }

        public String updatedAt() {
            return audit.updatedAt();
        }

        public boolean inFlight() {
            return audit.inFlight();
        }
    }
}
