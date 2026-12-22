package com.lightningpom.pipeline.core.pipeline;

import java.util.List;
import java.util.UUID;

/** Approvers and timeout policy of an APPROVAL stage config. */
public record StageConfigApproval(
        List<UUID> approverIds, Integer approvalTimeoutSeconds, String approvalTimeoutAction) {}
