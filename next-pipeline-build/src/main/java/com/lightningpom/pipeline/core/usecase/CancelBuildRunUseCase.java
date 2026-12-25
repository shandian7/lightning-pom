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
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Files a correlated stop and leaves the run active until the runner confirms that its process tree exited.
 * A lost session or a missed acknowledgement is a failure, never a fabricated cancellation.
 */
public final class CancelBuildRunUseCase {

    private static final System.Logger LOG = System.getLogger(CancelBuildRunUseCase.class.getName());

    public static final Action ACTION = Action.MANAGE_BUILDS;
    public static final String VERB = "build.cancel";
    public static final Duration DEFAULT_ACK_TIMEOUT = Duration.ofSeconds(60);

    private final BuildRunStore runs;
    private final BuildConfigStore configs;
    private final BuildGateway gateway;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;
    private final Duration ackTimeout;

    public CancelBuildRunUseCase(
            BuildRunStore runs,
            BuildGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this(runs, null, gateway, audit, unitOfWork, auditGaps, DEFAULT_ACK_TIMEOUT);
    }

    public CancelBuildRunUseCase(
            BuildRunStore runs,
            BuildConfigStore configs,
            BuildGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this(runs, configs, gateway, audit, unitOfWork, auditGaps, DEFAULT_ACK_TIMEOUT);
    }

    public CancelBuildRunUseCase(
            BuildRunStore runs,
            BuildConfigStore configs,
            BuildGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            Duration ackTimeout) {
        this.runs = runs;
        this.configs = configs;
        this.gateway = gateway;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
        this.ackTimeout =
                ackTimeout == null || ackTimeout.isNegative() || ackTimeout.isZero() ? DEFAULT_ACK_TIMEOUT : ackTimeout;
    }

    public BuildRun cancel(Principal caller, TenantId tenant, UUID configId, UUID runId, Instant now) {
        return cancel(caller, tenant, configId, runId, now, runId.toString(), runId.toString(), 1, null);
    }

    /** A pipeline supplies its own correlation identity so one ACK can close both the build and its stage. */
    public BuildRun cancel(
            Principal caller,
            TenantId tenant,
            UUID configId,
            UUID runId,
            Instant now,
            String pipelineRunId,
            String stageRunId,
            int attempt,
            String ackToken) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        BuildRun run = BuildRunScope.require(caller, tenant, configId, runId, runs, configs, ACTION);
        if (run.isTerminal() || run.cancelRequestedAt() != null) {
            return run;
        }
        String token =
                ackToken == null || ackToken.isBlank() ? UUID.randomUUID().toString() : ackToken;
        Instant deadline = now.plus(ackTimeout);
        if (!runs.requestCancel(tenant, runId, token, deadline, now)) {
            return runs.find(tenant, runId).orElse(run);
        }
        try {
            gateway.cancel(run.runnerId(), runId.toString(), pipelineRunId, stageRunId, attempt, token, true);
        } catch (AgentUnreachableException e) {
            runs.finish(tenant, runId, BuildRunStatus.FAILED, null, BuildRun.RUNNER_LOST, null, false, now);
            return runs.find(tenant, runId).orElse(run);
        }

        String detail = AuditDetails.of(
                "runId", runId.toString(),
                "pipelineRunId", pipelineRunId,
                "stageRunId", stageRunId,
                "attempt", attempt,
                "status", "CANCELLING");
        try {
            unitOfWork.run(() ->
                    audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.RUN + runId, detail, now)));
        } catch (RuntimeException rolledBack) {
            AuditGapSupport.record(
                    auditGaps, LOG, "action=" + VERB + " runId=" + runId + " tenant=" + tenant, rolledBack);
        }
        return runs.find(tenant, runId).orElse(run);
    }
}
