package com.lightningpom.core.pipeline;

/** V2 approval scope and decision quorum; approvers remain in the stage config snapshot. */
public record PipelineApprovalPolicy(Scope scope, int quorum, String onReject) {

    public enum Scope {
        PIPELINE,
        BRANCH
    }

    public PipelineApprovalPolicy {
        scope = scope == null ? Scope.PIPELINE : scope;
        quorum = quorum <= 0 ? 1 : quorum;
        onReject = onReject == null ? "FAIL" : onReject;
    }
}
