package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import java.util.List;

/** Optional v2 stage behavior stored independently from the reusable executor config. */
public record PipelineStageOrchestration(
        String when,
        PipelineJoin join,
        PipelineRetry retry,
        PipelineMatrix matrix,
        PipelineRepeat repeat,
        PipelineSubPipeline pipeline,
        List<PipelineOutput> outputs,
        String concurrencyKey,
        PipelineApprovalPolicy approval,
        PipelineFailurePolicy failurePolicy) {

    public PipelineStageOrchestration {
        join = join == null ? PipelineJoin.implicit() : join;
        outputs = outputs == null ? List.of() : List.copyOf(outputs);
    }

    public PipelineStageOrchestration(
            String when,
            PipelineJoin join,
            PipelineRetry retry,
            PipelineMatrix matrix,
            PipelineRepeat repeat,
            PipelineSubPipeline pipeline,
            List<PipelineOutput> outputs,
            String concurrencyKey,
            PipelineApprovalPolicy approval) {
        this(when, join, retry, matrix, repeat, pipeline, outputs, concurrencyKey, approval, null);
    }

    public static PipelineStageOrchestration empty() {
        return new PipelineStageOrchestration(null, null, null, null, null, null, List.of(), null, null);
    }
}
