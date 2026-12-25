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
package com.lightningpom.ai.controlplane.mcp.client;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** A validated tools/list entry plus its complete original JSON object for later WP1 sync. */
public record RemoteMcpTool(
        String name,
        String description,
        Map<String, Object> inputSchema,
        Map<String, Object> annotations,
        Map<String, Object> definition) {

    public RemoteMcpTool {
        // Jackson JSON objects may contain explicit null values; Map.copyOf would reject them.
        definition = immutableNullableMap(definition);
        inputSchema = inputSchema == null ? Map.of() : immutableNullableMap(inputSchema);
        annotations = annotations == null ? Map.of() : immutableNullableMap(annotations);
        description = description == null ? "" : description;
    }

    private static Map<String, Object> immutableNullableMap(Map<String, Object> source) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }
}
