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

import static com.lightningpom.pipeline.core.pipeline.PipelineValidator.MAX_CONFIG_BYTES;
import static com.lightningpom.pipeline.core.pipeline.PipelineValidator.MAX_ENVIRONMENT_ENTRIES;
import static com.lightningpom.pipeline.core.pipeline.PipelineValidator.MAX_ENVIRONMENT_VALUE_CHARS;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.AssetStore;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** SCRIPT environment and secret-reference field checks for {@link PipelineStageRules}. */
final class PipelineScriptFieldRules {

    private final AssetStore assets;

    PipelineScriptFieldRules(AssetStore assets) {
        this.assets = assets;
    }

    void validateFields(TenantId tenant, PipelineStageConfig config) {
        validateEnvironment(config);
        validateSecrets(tenant, config.secretRefs());
    }

    private void validateEnvironment(PipelineStageConfig config) {
        if (config.environment().size() > MAX_ENVIRONMENT_ENTRIES) {
            throw new StageRefInvalidException("SCRIPT environment has too many entries");
        }
        int bytes = 0;
        for (Map.Entry<String, String> entry : config.environment().entrySet()) {
            bytes += checkedEntryLength(entry);
        }
        if (bytes > MAX_CONFIG_BYTES) {
            throw new StageRefInvalidException("SCRIPT environment exceeds 16 KiB");
        }
    }

    private static int checkedEntryLength(Map.Entry<String, String> entry) {
        if (!environmentEntryValid(entry)) {
            throw new StageRefInvalidException("SCRIPT environment key or value is invalid");
        }
        return entry.getKey().length() + entry.getValue().length();
    }

    private static boolean environmentEntryValid(Map.Entry<String, String> entry) {
        return entry.getKey().matches("[A-Za-z_][A-Za-z0-9_]*")
                && !entry.getKey().toUpperCase(Locale.ROOT).matches(PipelineValidator.SENSITIVE_ENVIRONMENT_KEY)
                && entry.getValue() != null
                && entry.getValue().length() <= MAX_ENVIRONMENT_VALUE_CHARS;
    }

    private void validateSecrets(TenantId tenant, Map<String, String> secretRefs) {
        for (Map.Entry<String, String> ref : secretRefs.entrySet()) {
            requireSecret(tenant, ref);
        }
    }

    private void requireSecret(TenantId tenant, Map.Entry<String, String> ref) {
        if (!ref.getKey().matches("[A-Za-z_][A-Za-z0-9_]*") || ref.getValue() == null) {
            throw new StageRefInvalidException("SCRIPT secretRef is missing or invalid");
        }
        if (assets.find(tenant, parseAssetId(ref.getValue())).isEmpty()) {
            throw new StageRefInvalidException("SCRIPT secretRef is missing or invalid");
        }
    }

    private static UUID parseAssetId(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException _) {
            throw new StageRefInvalidException("SCRIPT secretRef is missing or invalid");
        }
    }
}
