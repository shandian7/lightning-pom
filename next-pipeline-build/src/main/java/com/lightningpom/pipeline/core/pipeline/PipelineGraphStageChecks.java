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

import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Stage-key and stage-content checks for v2 graph indexing, extracted from {@link PipelineGraphTopology}. */
final class PipelineGraphStageChecks {

    private static final Pattern STAGE_KEY = Pattern.compile("[a-z][a-z0-9_-]{0,63}");

    private PipelineGraphStageChecks() {}

    static void validateStageEntry(
            PipelineDraft.Stage stage, Map<String, PipelineDraft.Stage> byKey, Set<Integer> positions) {
        if (stage == null
                || stage.stageKey() == null
                || !STAGE_KEY.matcher(stage.stageKey()).matches()
                || byKey.containsKey(stage.stageKey())) {
            throw new PipelineGraphInvalidException("stageKey must be unique and match [a-z][a-z0-9_-]{0,63}");
        }
        if (!positions.add(stage.positionIndex())) {
            throw new PipelineGraphInvalidException("positionIndex must be unique");
        }
        validateStageContent(stage);
    }

    private static void validateStageContent(PipelineDraft.Stage stage) {
        if (stage.kind() == null || stage.config() == null || stage.configJson() == null) {
            throw new PipelineGraphInvalidException("every stage needs kind, config and configJson");
        }
        if (stage.configJson().getBytes(StandardCharsets.UTF_8).length > PipelineValidator.MAX_CONFIG_BYTES) {
            throw new PipelineLimitExceededException("stage config_json exceeds 16 KiB");
        }
        if (stage.parallelGroup() != null && !stage.parallelGroup().isBlank()) {
            throw new PipelineGraphInvalidException("v2 stages cannot declare parallelGroup");
        }
        if (!PipelineGraphLimits.FAILURE_POLICIES.contains(stage.failurePolicy())) {
            throw new PipelineGraphInvalidException("v2 stage failurePolicy is invalid");
        }
    }
}
