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

import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.util.List;

/**
 * The explicit, pure stage-config upgrade. Only RELEASE has a v2 config today: more than one upstream
 * BUILD stage, plus a per-target upstream override. Every other stage kind keeps configVersion 1.
 */
public final class PipelineStageConfigUpgrader {

    public record Upgraded(int configVersion, PipelineStageConfig config, String configJson) {}

    private PipelineStageConfigUpgrader() {}

    public static Upgraded upgrade(PipelineStageKind kind, int configVersion, PipelineStageConfig config) {
        if (config == null) {
            throw new PipelineFormatUnsupportedException("stage config is required");
        }
        if (configVersion == 2) {
            if (kind != PipelineStageKind.RELEASE) {
                throw new PipelineFormatUnsupportedException("configVersion 2 is supported only for RELEASE");
            }
            return new Upgraded(2, config, PipelineJson.writeConfig(config));
        }
        if (configVersion != 1) {
            throw new PipelineFormatUnsupportedException("unsupported stage configVersion " + configVersion);
        }
        if (kind != PipelineStageKind.RELEASE) {
            return new Upgraded(1, config, PipelineJson.writeConfig(config));
        }
        return releaseV1ToV2(config);
    }

    private static Upgraded releaseV1ToV2(PipelineStageConfig config) {
        List<String> upstreams = config.upstreams();
        if (config.upstreamStageKey() == null || !config.upstreamStageKeys().isEmpty() || upstreams.size() != 1) {
            throw new PipelineGraphInvalidException("RELEASE v1 needs exactly one upstreamStageKey");
        }
        List<PipelineReleaseTargetConfig> targets = config.targets();
        if (targets.isEmpty() || targets.size() > 100) {
            throw new PipelineGraphInvalidException("RELEASE needs 1 to 100 targets");
        }
        String upstream = config.upstreamStageKey();
        List<PipelineReleaseTargetConfig> upgradedTargets =
                targets.stream().map(target -> upgradeTarget(target, upstream)).toList();
        PipelineStageConfig upgraded = PipelineStageConfig.releaseV2(
                List.of(upstream), upgradedTargets, config.preScriptId(), config.postScriptId());
        return new Upgraded(2, upgraded, PipelineJson.writeConfig(upgraded));
    }

    /** A v1 target carries no upstream of its own, so the stage-level key is written onto every one. */
    private static PipelineReleaseTargetConfig upgradeTarget(PipelineReleaseTargetConfig target, String upstream) {
        if (target.upstreamStageKey() != null) {
            throw new PipelineGraphInvalidException("RELEASE v1 targets cannot override upstreamStageKey");
        }
        return new PipelineReleaseTargetConfig(
                target.agentId(), target.rootId(), target.path(), target.replaceExisting(), upstream);
    }
}
