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
package com.lightningpom.core.pipeline;

/** Feature gates for phase-three capabilities; every gate is off unless explicitly enabled. */
public record PipelineFeatures(
        boolean orchestration,
        boolean dag,
        boolean joins,
        boolean conditions,
        boolean matrix,
        boolean loops,
        boolean subpipelines,
        boolean chains,
        boolean crossTenant,
        boolean crossTenantTemplates,
        boolean graphEditor) {

    public static PipelineFeatures disabled() {
        return new PipelineFeatures(false, false, false, false, false, false, false, false, false, false, false);
    }

    public void requireDefinition(int formatVersion) {
        if (formatVersion != 1 && formatVersion != 2) {
            throw new PipelineFormatUnsupportedException("unsupported pipeline formatVersion " + formatVersion);
        }
        if (formatVersion == 2 && (!orchestration || !dag)) {
            throw new PipelineDagDisabledException("pipeline DAG orchestration is disabled");
        }
    }

    public void requireChains() {
        if (!chains) {
            throw new PipelineChainsDisabledException("pipeline chains are disabled");
        }
    }
}
