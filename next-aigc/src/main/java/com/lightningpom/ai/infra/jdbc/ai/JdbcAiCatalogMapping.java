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
package com.lightningpom.ai.infra.jdbc.ai;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.ai.AiCatalogStore.Credential;
import com.lightningpom.core.ai.AiCatalogStore.Model;
import com.lightningpom.core.ai.AiCatalogStore.Preference;
import com.lightningpom.core.ai.AiCatalogStore.Provider;
import com.lightningpom.core.asset.SealedSecret;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Row mapping and JSON encoding for {@link JdbcAiCatalogStore}. */
final class JdbcAiCatalogMapping {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<List<String>>() {};
    private static final TypeReference<Map<String, Object>> OBJECT_MAP = new TypeReference<Map<String, Object>>() {};

    private JdbcAiCatalogMapping() {}

    static Provider mapProvider(ResultSet rs, int rowNum) throws SQLException {
        return new Provider(
                UUID.fromString(rs.getString("id")),
                rs.getString("provider_code"),
                rs.getString("name"),
                rs.getString("logo_key"),
                rs.getString("base_url"),
                decodeCapabilities(rs.getString("capabilities")),
                rs.getInt("sort_order"),
                rs.getBoolean("enabled"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
    }

    static Model mapModel(ResultSet rs, int rowNum) throws SQLException {
        return new Model(
                UUID.fromString(rs.getString("id")),
                UUID.fromString(rs.getString("provider_id")),
                rs.getString("model_type"),
                rs.getString("model_name"),
                rs.getString("display_name"),
                decodeMap(rs.getString("default_params")),
                decodeMap(rs.getString("ext_data")),
                rs.getInt("sort_order"),
                rs.getBoolean("enabled"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
    }

    static Credential mapCredential(ResultSet rs, int rowNum) throws SQLException {
        return new Credential(
                TenantId.parse(rs.getString("tenant_id")),
                UUID.fromString(rs.getString("provider_id")),
                new SealedSecret(rs.getString("sealed_value"), rs.getInt("key_version")),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
    }

    static Preference mapPreference(ResultSet rs, int rowNum) throws SQLException {
        return new Preference(
                TenantId.parse(rs.getString("tenant_id")),
                UUID.fromString(rs.getString("model_id")),
                rs.getBoolean("enabled"),
                rs.getBoolean("is_default"),
                rs.getString("default_type"),
                decodeMap(rs.getString("params_override")),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
    }

    static String encodeCapabilities(List<String> capabilities) {
        if (capabilities == null || capabilities.isEmpty()) {
            return "[]";
        }
        return JSON.writeValueAsString(capabilities);
    }

    static String encodeMap(Map<String, Object> values) {
        if (values == null || values.isEmpty()) {
            return "{}";
        }
        return JSON.writeValueAsString(values);
    }

    static List<String> decodeCapabilities(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return JSON.readValue(json, STRING_LIST);
    }

    static Map<String, Object> decodeMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        return JSON.readValue(json, OBJECT_MAP);
    }
}
