package com.lightningpom.pipeline.core.pipeline;

import java.util.List;

/** Portable approver ids and timeout policy of one template stage config. */
public record PortableStageApproval(
        List<String> approverIds, Integer approvalTimeoutSeconds, String approvalTimeoutAction) {}
