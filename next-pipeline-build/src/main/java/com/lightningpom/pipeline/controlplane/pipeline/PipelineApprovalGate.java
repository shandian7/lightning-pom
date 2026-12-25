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
package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineApproval;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunWriter;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageWriter;
import com.lightningpom.protocol.BuildLogStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * The approval gate: it turns a stage into a durable question with a deadline, and keeps the run paused for the
 * answer.
 *
 * <p>The gate never decides approval - a human does. What it owns is the transaction that has to be atomic: the
 * approval row, the stage that waits on it, and the pause of the run either happen together or not at all.
 */
final class PipelineApprovalGate {

    private static final Duration APPROVAL_LEASE_GRACE = Duration.ofSeconds(30);

    private final PipelineRunWriter runs;
    private final PipelineStageWriter stages;
    private final PipelineApprovalStore approvals;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final PipelineLogSink logs;

    PipelineApprovalGate(
            PipelineRunWriter runs,
            PipelineStageWriter stages,
            PipelineApprovalStore approvals,
            UnitOfWork unitOfWork,
            Clock clock,
            PipelineLogSink logs) {
        this.runs = runs;
        this.stages = stages;
        this.approvals = approvals;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.logs = logs;
    }

    /** Creates the approval row and parks the stage (and, for a branch, the run) until it is answered. */
    void createWait(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
        Instant now = clock.instant();
        Instant deadline = now.plusSeconds(definition.config().approvalTimeoutSeconds());
        PipelineApproval approval = new PipelineApproval(
                UUID.randomUUID(),
                run.tenantId(),
                stage.id(),
                PipelineApprovalStatus.PENDING,
                now,
                deadline,
                definition.config().approverIds(),
                null,
                null,
                null);
        boolean branch = definition.orchestration().approval() != null
                && definition.orchestration().approval().scope() == PipelineApprovalPolicy.Scope.BRANCH;
        unitOfWork.run(() -> {
            approvals.create(approval, run.fencingToken());
            boolean waiting = branch
                    ? stages.waitStageApproval(run.tenantId(), run.id(), stage.id(), run.fencingToken(), deadline, now)
                    : runs.pauseForApproval(
                            run.tenantId(),
                            run.id(),
                            stage.id(),
                            run.fencingToken(),
                            deadline,
                            deadline.plus(APPROVAL_LEASE_GRACE),
                            now);
            if (!waiting) {
                throw new IllegalStateException("approval stage could not wait under the current lease");
            }
        });
        logs.write(run, stage, BuildLogStream.STDOUT, "waiting for approvers deadline=" + deadline.toEpochMilli());
    }
}
