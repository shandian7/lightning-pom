package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import java.util.Set;

/** Package-private ceilings and vocabularies shared by the v2 graph validators. */
final class PipelineGraphLimits {

    static final int MAX_PARAMETERS = 50;
    static final int MAX_OUTPUTS = 50;
    static final Set<String> EDGE_TERMINAL_STATUSES = Set.of("SUCCESS", "FAILURE", "PARTIAL", "ANY_TERMINAL", "ALWAYS");
    static final Set<PipelineFailurePolicy> FAILURE_POLICIES = Set.of(
            PipelineFailurePolicy.STOP_PIPELINE, PipelineFailurePolicy.STOP_BRANCH, PipelineFailurePolicy.CONTINUE);

    private PipelineGraphLimits() {}
}
