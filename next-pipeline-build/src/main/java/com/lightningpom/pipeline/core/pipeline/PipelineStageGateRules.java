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
package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineJoin;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Approval and join gate rules for one stage, kept out of the stage validator's wiring. */
final class PipelineStageGateRules {

    private final PipelineFeatures features;

    PipelineStageGateRules(PipelineFeatures features) {
        this.features = features;
    }

    void validateApproval(PipelineDraft.Stage stage) {
        PipelineStageConfig config = stage.config();
        List<UUID> approvers = config.approverIds();
        if (approvers.isEmpty()
                || approvers.size() > PipelineGraphLimits.MAX_PARAMETERS
                || new HashSet<>(approvers).size() != approvers.size()) {
            throw new PipelineGraphInvalidException("APPROVAL needs 1 to 50 distinct approvers and a valid timeout");
        }
        validateApprovalTimeout(config);
        PipelineApprovalPolicy policy = stage.orchestration().approval();
        if (policy == null || !validPolicy(policy, approvers.size())) {
            throw new PipelineGraphInvalidException("APPROVAL quorum or rejection policy is invalid");
        }
        if ((policy.scope() == PipelineApprovalPolicy.Scope.BRANCH || policy.quorum() > 1) && !features.joins()) {
            throw new PipelineDagDisabledException("BRANCH and quorum approvals are disabled");
        }
    }

    void validateJoin(PipelineDraft.Stage stage, PipelineJoin join, Map<String, Set<String>> ancestors) {
        if (join == null || !join.declared()) {
            if (hasIndependentUpstreams(stage, ancestors)) {
                throw new PipelineGraphInvalidException(
                        "a stage joining independent branches must declare an explicit join");
            }
            return;
        }
        if (join.mode() == PipelineJoin.Mode.ALL) {
            validateAllJoin(join);
            return;
        }
        if (!features.joins()) {
            throw new PipelineDagDisabledException("ANY/QUORUM joins are disabled");
        }
        validateQuorumJoin(stage, join);
    }

    private static void validateApprovalTimeout(PipelineStageConfig config) {
        Integer timeout = config.approvalTimeoutSeconds();
        if (timeout == null || timeout < 60 || timeout > 604800 || !"FAIL".equals(config.approvalTimeoutAction())) {
            throw new PipelineGraphInvalidException("APPROVAL needs 1 to 50 distinct approvers and a valid timeout");
        }
    }

    private static boolean validPolicy(PipelineApprovalPolicy policy, int approverCount) {
        return policy.quorum() >= 1 && policy.quorum() <= approverCount && "FAIL".equals(policy.onReject());
    }

    private static void validateAllJoin(PipelineJoin join) {
        if (join.quorum() != null || join.cancelRemaining()) {
            throw new PipelineGraphInvalidException("ALL joins cannot declare a quorum or cancelRemaining");
        }
    }

    private static void validateQuorumJoin(PipelineDraft.Stage stage, PipelineJoin join) {
        if (join.mode() == PipelineJoin.Mode.QUORUM
                && (join.quorum() == null
                        || join.quorum() < 1
                        || join.quorum() > stage.dependsOn().size())) {
            throw new PipelineGraphInvalidException("QUORUM must be between 1 and the dependency count");
        }
    }

    private boolean hasIndependentUpstreams(PipelineDraft.Stage stage, Map<String, Set<String>> ancestors) {
        List<String> upstreams =
                stage.dependsOn().stream().map(PipelineDependency::stageKey).toList();
        for (int i = 0; i < upstreams.size(); i++) {
            for (int j = i + 1; j < upstreams.size(); j++) {
                String left = upstreams.get(i);
                String right = upstreams.get(j);
                if (!ancestors.get(left).contains(right)
                        && !ancestors.get(right).contains(left)) {
                    return true;
                }
            }
        }
        return false;
    }
}
