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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Writes a release target's or a batch's terminal, and records that it ended.
 *
 * <p>The actor is the row's own {@code requestedBy}: the orchestration outlives the HTTP request, so the
 * person who asked is the only actor there is. The compare-and-set is the store's, so two finishes - a
 * driver and, say, a retry - keep the first answer and only one event reaches the chain.
 *
 * <p>The returned boolean is the store's answer, not a failure: false means the row was already terminal
 * or is not this tenant's, and the caller has nothing left to write.
 *
 * <p>An append that rolls back is an audit gap the chain check cannot see - the release really did happen
 * on the machines. It is counted and logged with the same structured line the other gateway-backed use
 * cases write, and the outcome is still returned.
 */
public final class FinishBuildReleaseUseCase {

    public static final String VERB = "build.release.finish";

    private static final System.Logger LOG = System.getLogger(FinishBuildReleaseUseCase.class.getName());

    private final BuildReleaseStore releases;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public FinishBuildReleaseUseCase(
            BuildReleaseStore releases, AuditRecorder audit, UnitOfWork unitOfWork, AuditGapCounter auditGaps) {
        this.releases = releases;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
    }

    /**
     * Ends one target row.
     *
     * @param failureReason the platform's code, or null on success; clipped by {@link BuildRelease}
     * @param failureDetail the operator-facing sentence, or null; clipped to the column's width here
     * @return false when the row was already terminal or is not this tenant's
     */
    public boolean finishTarget(
            TenantId tenant,
            UUID targetId,
            BuildReleaseStatus status,
            int artifactCount,
            long artifactBytes,
            String failureReason,
            String failureDetail,
            Instant now) {
        if (status == null || !status.isTerminal()) {
            throw new IllegalArgumentException(
                    "a release target finishes as SUCCEEDED, FAILED or CANCELLED, not " + status);
        }
        if (artifactCount < 0 || artifactBytes < 0) {
            throw new IllegalArgumentException("a release cannot deliver a negative amount");
        }
        Optional<BuildRelease> found = releases.findTarget(tenant, targetId);
        if (found.isEmpty()) {
            return false;
        }
        BuildRelease target = found.get();
        String detailText = clip(failureDetail, BuildRelease.MAX_DETAIL_CHARS);
        BuildRelease terminal = new BuildRelease(
                target.id(),
                target.batchId(),
                target.tenant(),
                target.configId(),
                target.runId(),
                status,
                target.targetAgentId(),
                target.rootId(),
                target.targetPath(),
                target.replaceExisting(),
                target.preScriptId(),
                target.postScriptId(),
                target.requestedBy(),
                target.requestedAt(),
                target.startedAt(),
                now,
                artifactCount,
                artifactBytes,
                failureReason,
                detailText);
        if (!releases.finishTarget(
                tenant,
                targetId,
                terminal.status(),
                terminal.artifactCount(),
                terminal.artifactBytes(),
                terminal.failureReason(),
                terminal.failureDetail(),
                now)) {
            return false;
        }

        String detail = AuditDetails.of(
                "runId",
                target.runId().toString(),
                "agent",
                target.targetAgentId().toString(),
                "root",
                target.rootId(),
                "path",
                target.targetPath(),
                "status",
                status,
                "count",
                artifactCount,
                "bytes",
                artifactBytes,
                "reason",
                failureReason == null ? "-" : failureReason);
        append(tenant, target.requestedBy(), targetId, detail, now);
        return true;
    }

    /**
     * Ends the batch with its aggregate.
     *
     * @param status SUCCEEDED, PARTIAL or FAILED; the record checks the counts against it
     * @param failureReason the platform's batch-level code, or null for SUCCEEDED/PARTIAL
     * @return false when the batch was already terminal or is not this tenant's
     */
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
            Instant now) {
        if (status == null || !status.isTerminal()) {
            throw new IllegalArgumentException(
                    "a release finishes as SUCCEEDED, PARTIAL, FAILED or CANCELLED, not " + status);
        }
        Optional<BuildReleaseBatch> found = releases.findBatch(tenant, batchId);
        if (found.isEmpty()) {
            return false;
        }
        BuildReleaseBatch batch = found.get();
        String detailText = clip(failureDetail, BuildReleaseBatch.MAX_DETAIL_CHARS);
        BuildReleaseBatch terminal = new BuildReleaseBatch(
                batch.id(),
                batch.tenant(),
                batch.configId(),
                batch.runId(),
                status,
                batch.targetCount(),
                succeededCount,
                failedCount,
                batch.preScriptId(),
                batch.postScriptId(),
                batch.requestedBy(),
                batch.requestedAt(),
                now,
                artifactCount,
                artifactBytes,
                failureReason,
                detailText);
        if (!releases.finishBatch(
                tenant,
                batchId,
                terminal.status(),
                terminal.succeededCount(),
                terminal.failedCount(),
                terminal.artifactCount(),
                terminal.artifactBytes(),
                terminal.failureReason(),
                terminal.failureDetail(),
                now)) {
            return false;
        }

        String detail = AuditDetails.of(
                "runId",
                batch.runId().toString(),
                "status",
                status,
                "count",
                succeededCount,
                "reason",
                failureReason == null ? "failed=" + failedCount : failureReason);
        append(tenant, batch.requestedBy(), batchId, detail, now);
        return true;
    }

    private void append(TenantId tenant, String actor, UUID releaseId, String detail, Instant now) {
        try {
            unitOfWork.run(() ->
                    audit.append(AuditEvent.of(tenant, actor, VERB, AuditTargets.RELEASE + releaseId, detail, now)));
        } catch (RuntimeException rolledBack) {
            AuditGapSupport.record(
                    auditGaps, LOG, "action=" + VERB + " releaseId=" + releaseId + " tenant=" + tenant, rolledBack);
        }
    }

    private static String clip(String detail, int max) {
        if (detail == null) {
            return null;
        }
        return detail.length() <= max ? detail : detail.substring(0, max);
    }
}
