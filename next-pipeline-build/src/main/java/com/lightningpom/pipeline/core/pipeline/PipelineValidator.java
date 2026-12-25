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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.util.List;
import java.util.Map;

/** Structural, reference and safety validation shared by save, copy, trigger and rerun. */
public final class PipelineValidator {

    public static final int MAX_STAGES = 50;
    public static final int MAX_CONFIG_BYTES = 16 * 1024;

    /**
     * The frozen definition a run carries. Fifty stages of 16 KiB config plus names and keys stays well under
     * this; the ceiling exists so a hostile or corrupted definition cannot make every later read of the run
     * row a megabyte-scale parse.
     */
    public static final int MAX_SNAPSHOT_BYTES = 1024 * 1024;

    /** What one stage's configuration becomes after resolution; four times its input ceiling. */
    public static final int MAX_RESOLVED_CONFIG_BYTES = 64 * 1024;

    public static final int MAX_ENVIRONMENT_ENTRIES = 64;
    public static final int MAX_ENVIRONMENT_VALUE_CHARS = 4096;
    static final String SENSITIVE_ENVIRONMENT_KEY =
            ".*(PASSWORD|PASSWD|SECRET|TOKEN|CREDENTIAL|PRIVATE_KEY|ACCESS_KEY|API_KEY).*";

    private final PipelineStageRules rules;

    public PipelineValidator(
            BuildConfigStore builds,
            GitRepositoryStore repositories,
            ScriptStore scripts,
            AlertChannelStore channels,
            AgentStore agents,
            AssetStore assets) {
        this.rules = new PipelineStageRules(builds, repositories, scripts, channels, agents, assets);
    }

    public void validateDefinitions(TenantId tenant, List<PipelineStageDefinition> stages) {
        rules.validate(
                tenant,
                stages == null ? List.of() : stages.stream().map(this::snapshot).toList());
    }

    public void validateSnapshot(TenantId tenant, PipelineDefinitionSnapshot snapshot) {
        if (snapshot == null) {
            throw new StageRefInvalidException("pipeline snapshot is required");
        }
        rules.validate(tenant, snapshot.stages());
    }

    private PipelineStageSnapshot snapshot(PipelineStageDefinition stage) {
        return new PipelineStageSnapshot(
                stage.stageKey(),
                stage.kind(),
                stage.positionIndex(),
                stage.configVersion(),
                stage.config(),
                stage.failurePolicy(),
                stage.runIf(),
                stage.timeoutSeconds(),
                stage.enabled(),
                stage.parallelGroup());
    }

    void validateKindFields(PipelineStageKind kind, PipelineStageConfig config) {
        rules.validateKindFields(kind, config);
    }

    void validateConfig(TenantId tenant, PipelineStageSnapshot stage, Map<String, PipelineStageSnapshot> prior) {
        rules.validateConfig(tenant, stage, prior);
    }

    public void validateRuntimeReferences(
            TenantId tenant, PipelineStageSnapshot stage, Map<String, PipelineStageSnapshot> prior) {
        rules.validateRuntimeReferences(tenant, stage, prior);
    }
}
