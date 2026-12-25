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

import static com.lightningpom.pipeline.core.pipeline.PipelineValidator.MAX_ENVIRONMENT_VALUE_CHARS;

import com.lightningpom.core.pipeline.PipelineStageKind;
import java.util.Locale;
import java.util.Map;

/** Field-shape, environment and timeout checks shared by the stage rules. */
final class PipelineStageChecks {

    private PipelineStageChecks() {}

    static boolean hasBuildConfig(PipelineStageConfig config) {
        return config.buildConfigId() != null;
    }

    static boolean hasScriptIdentity(PipelineStageConfig config) {
        return config.scriptId() != null
                || config.agentId() != null
                || !config.agentIds().isEmpty();
    }

    static boolean hasScriptPayload(PipelineStageConfig config) {
        return !config.variables().isEmpty() || hasSecretEnvironment(config);
    }

    static boolean hasSecretEnvironment(PipelineStageConfig config) {
        return !config.secretRefs().isEmpty() || !config.environment().isEmpty();
    }

    static boolean hasReleaseConfig(PipelineStageConfig config) {
        return config.upstreamStageKey() != null
                || !config.upstreamStageKeys().isEmpty()
                || !config.targets().isEmpty()
                || config.preScriptId() != null
                || config.postScriptId() != null;
    }

    static boolean hasNotifyConfig(PipelineStageConfig config) {
        return config.channelId() != null || config.templateId() != null;
    }

    static boolean hasApprovalConfig(PipelineStageConfig config) {
        return !config.approverIds().isEmpty()
                || config.approvalTimeoutSeconds() != null
                || config.approvalTimeoutAction() != null;
    }

    static void validateVariables(Map<String, String> variables) {
        for (Map.Entry<String, String> entry : variables.entrySet()) {
            if (!entry.getKey().matches("[A-Za-z_][A-Za-z0-9_]*")
                    || entry.getKey().toUpperCase(Locale.ROOT).matches(PipelineValidator.SENSITIVE_ENVIRONMENT_KEY)
                    || entry.getValue() == null
                    || entry.getValue().length() > MAX_ENVIRONMENT_VALUE_CHARS) {
                throw new StageRefInvalidException("stage variable key or value is invalid");
            }
        }
    }

    static void validateTimeout(PipelineStageSnapshot stage) {
        int min = stage.kind() == PipelineStageKind.BUILD || stage.kind() == PipelineStageKind.RELEASE ? 60 : 1;
        int max = switch (stage.kind()) {
            case BUILD -> 7200;
            case SCRIPT, NOTIFY -> 600;
            case RELEASE, PIPELINE -> 86400;
            case APPROVAL -> 86400;
        };
        if (stage.timeoutSeconds() < min || stage.timeoutSeconds() > max) {
            throw new StageRefInvalidException(stage.kind() + " timeoutSeconds must be between " + min + " and " + max);
        }
    }
}
