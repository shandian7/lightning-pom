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
package com.lightningpom.pipeline.controlplane.pipeline.view;

import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineArtifactService;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelOutcome;
import com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The serialized answer shapes of the pipeline run endpoints, kept out of the controller. */
public final class PipelineRunViews {

    private PipelineRunViews() {}

    public record PipelineGraphView(List<PipelineGraphNodeView> nodes, List<PipelineGraphEdgeView> edges) {}

    public record PipelineGraphEdgeView(
            String id, String from, String to, String fromStageKey, String toStageKey, String when, String state) {}

    public record CrossTenantRunView(
            UUID id,
            UUID definitionId,
            PipelineRunStatus status,
            String errorCode,
            String errorMessage,
            Long startedAtEpochMillis,
            Long endedAtEpochMillis,
            boolean outputsAllowed,
            Map<String, Object> outputs) {}

    public record PipelineLogEntryView(long seq, String stream, String text) {}

    public record PipelineLogView(List<PipelineLogEntryView> entries, long nextSeq, boolean done, boolean truncated) {
        public PipelineLogView {
            entries = List.copyOf(entries);
        }
    }

    public record PipelineArtifactView(
            UUID id,
            UUID stageRunId,
            int attempt,
            UUID buildRunId,
            UUID configId,
            long buildNo,
            UUID runnerId,
            String artifactRoot,
            String manifestPath,
            String manifestSha256,
            int fileCount,
            long totalBytes,
            Long expiresAtEpochMillis,
            PipelineArtifactStatus status) {}

    public record PipelineManifestView(
            List<PipelineArtifactService.Entry> entries, String nextAfterPath, boolean hasMore) {}

    public record PipelineCancelView(
            PipelineCancelOutcome outcome, UUID runId, PipelineRunStatus status, Long cancelRequestedAtEpochMillis) {}

    public record DecideApproval(String comment) {}

    public record RetryStage(String instanceKey, String targetKey, String idempotencyKey) {}

    public record PipelineApprovalView(
            UUID id,
            UUID stageRunId,
            PipelineApprovalStatus status,
            Long requestedAtEpochMillis,
            Long deadlineAtEpochMillis,
            List<UUID> approverIds,
            Long decidedAtEpochMillis,
            String decidedBy,
            String comment,
            List<PipelineApprovalVoteView> votes) {}

    public record PipelineApprovalVoteView(
            UUID approverId, String decision, String comment, Long decidedAtEpochMillis) {}

    public record RerunPipeline(Boolean useCurrentDefinition, String idempotencyKey) {}

    public record PausePipeline(String reason) {}

    public record PipelineRerunAccepted(UUID id) {}

    public record PipelineRunListItemView(
            UUID id,
            UUID definitionId,
            long runNo,
            PipelineRunStatus status,
            PipelineTriggerSource triggerSource,
            PipelineExecutionMode executionMode,
            Long startedAtEpochMillis,
            Long endedAtEpochMillis) {}
}
