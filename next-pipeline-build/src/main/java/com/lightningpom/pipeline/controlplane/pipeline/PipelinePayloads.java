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
package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * The JSON half of pipeline execution, shared by every collaborator that reads a snapshot or writes a row.
 *
 * <p>Kept separate from the executor so the mapper and the exact error each failure path reports live in one
 * place: a stage row's resolved config is capped, a run's outputs are serialized once at the end, and an
 * unreadable snapshot always surfaces as the same "definition snapshot is invalid".
 */
final class PipelinePayloads {

    static final ObjectMapper MAPPER = new ObjectMapper();

    private PipelinePayloads() {}

    /** Reads a parameter map; malformed JSON becomes an empty map rather than a failed tick. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> readMap(String json) {
        try {
            return MAPPER.readValue(json, Map.class);
        } catch (RuntimeException _) {
            return Map.of();
        }
    }

    /**
     * Serializes a resolved stage config into the capped row form. The ceiling keeps one stage from turning its
     * row into a document the console cannot page through.
     */
    static String writeStageConfig(Object value) {
        final String json;
        try {
            json = MAPPER.writeValueAsString(value);
        } catch (RuntimeException e) {
            throw new IllegalStateException("cannot encode resolved pipeline config", e);
        }
        if (json.getBytes(StandardCharsets.UTF_8).length > PipelineValidator.MAX_RESOLVED_CONFIG_BYTES) {
            throw new StageRefInvalidException("resolved stage config exceeds 64 KiB");
        }
        return json;
    }

    /** Serializes a run's aggregate outputs; the message is the one the run row records on failure. */
    static String writeRunOutputs(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JacksonException invalid) {
            throw new IllegalStateException("pipeline run outputs cannot be serialized", invalid);
        }
    }

    /** One-line, capped message for a row: newlines folded out and length clipped. */
    static String boundedMessage(String message) {
        if (message == null) {
            return null;
        }
        String cleaned = message.replace("\n", " ").replace("\r", " ");
        return cleaned.length() > 512 ? cleaned.substring(0, 512) : cleaned;
    }

    /** Parses the definition snapshot a run was created from, or fails with the message the caller reports. */
    static PipelineDefinitionSnapshot definitionSnapshot(PipelineRun run) {
        try {
            return MAPPER.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class);
        } catch (RuntimeException e) {
            throw new IllegalStateException("definition snapshot is invalid", e);
        }
    }
}
