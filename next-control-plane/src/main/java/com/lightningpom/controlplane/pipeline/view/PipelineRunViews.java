package com.lightningpom.controlplane.pipeline.view;

import com.lightningpom.controlplane.pipeline.PipelineArtifactService;
import com.lightningpom.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.core.pipeline.PipelineArtifactStatus;
import com.lightningpom.core.pipeline.PipelineCancelOutcome;
import com.lightningpom.core.pipeline.PipelineExecutionMode;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The serialized answer shapes of the pipeline run endpoints, kept out of the controller. */
public final class PipelineRunViews {

    private PipelineRunViews() {}

    public record PipelineGraphView(List<PipelineGraphNodeView> nodes, List<PipelineGraphEdgeView> edges) {}

    private static UUID localSubRunDefinition(PipelineStageSnapshot definition) {
        if (definition.orchestration().pipeline() == null) {
            return null;
        }
        try {
            return UUID.fromString(definition.orchestration().pipeline().definitionId());
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    public record PipelineGraphEdgeView(
            String id, String from, String to, String fromStageKey, String toStageKey, String when, String state) {}

    private static String redactLogText(String text) {
        if (text == null) {
            return null;
        }
        return text.replaceAll("(?i)(authorization|token|secret|password|api[_-]?key)=([^\\s,;]+)", "$1=[REDACTED]")
                .replaceAll("(?i)(https?://)[^/@\\s:]+:[^/@\\s]+@", "$1[REDACTED]@")
                .replaceAll("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}", "[id]");
    }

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
