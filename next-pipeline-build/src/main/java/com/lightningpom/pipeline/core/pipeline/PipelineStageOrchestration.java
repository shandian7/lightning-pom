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
