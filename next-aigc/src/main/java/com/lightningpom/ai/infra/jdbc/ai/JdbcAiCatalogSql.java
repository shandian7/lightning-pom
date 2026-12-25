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

/** SQL statements used by {@link JdbcAiCatalogStore}. */
final class JdbcAiCatalogSql {

    private JdbcAiCatalogSql() {}

    static final String PROVIDER_COLUMNS = "id, provider_code, name, logo_key, base_url, capabilities,"
            + " sort_order, enabled, created_at_epoch_millis, updated_at_epoch_millis";

    static final String MODEL_COLUMNS = "id, provider_id, model_type, model_name, display_name,"
            + " default_params, ext_data, sort_order, enabled, created_at_epoch_millis, updated_at_epoch_millis";

    static final String CREDENTIAL_COLUMNS =
            "tenant_id, provider_id, sealed_value, key_version, updated_at_epoch_millis";

    static final String PREFERENCE_COLUMNS =
            "tenant_id, model_id, enabled, is_default, default_type," + " params_override, updated_at_epoch_millis";

    static final String LIST_PROVIDERS = "SELECT " + PROVIDER_COLUMNS + " FROM ai_provider ORDER BY sort_order, name";

    static final String FIND_PROVIDER = "SELECT " + PROVIDER_COLUMNS + " FROM ai_provider WHERE id = ?";

    static final String INSERT_PROVIDER =
            "INSERT INTO ai_provider (" + PROVIDER_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    static final String UPDATE_PROVIDER = "UPDATE ai_provider SET provider_code = ?, name = ?, logo_key = ?,"
            + " base_url = ?, capabilities = ?, sort_order = ?, enabled = ?, updated_at_epoch_millis = ?"
            + " WHERE id = ?";

    static final String COUNT_PROVIDER_MODELS = "SELECT COUNT(*) FROM ai_model WHERE provider_id = ?";

    static final String COUNT_PROVIDER_CREDENTIALS =
            "SELECT COUNT(*) FROM ai_provider_credential WHERE provider_id = ?";

    static final String DELETE_PROVIDER = "DELETE FROM ai_provider WHERE id = ?";

    static final String CLEAR_MODEL_DEFAULT = "UPDATE ai_tenant_model SET enabled = FALSE,"
            + " is_default = FALSE, default_type = NULL WHERE model_id = ?";

    static final String CLEAR_PROVIDER_DEFAULTS = "UPDATE ai_tenant_model SET enabled = FALSE,"
            + " is_default = FALSE, default_type = NULL WHERE model_id IN"
            + " (SELECT id FROM ai_model WHERE provider_id = ?)";

    static final String UPDATE_PROVIDER_SORT = "UPDATE ai_provider SET sort_order = ? WHERE id = ?";

    static final String LIST_MODELS = "SELECT " + MODEL_COLUMNS + " FROM ai_model"
            + " WHERE (? IS NULL OR provider_id = ?) AND (? IS NULL OR model_type = ?)"
            + " ORDER BY provider_id, sort_order, model_name";

    static final String FIND_MODEL = "SELECT " + MODEL_COLUMNS + " FROM ai_model WHERE id = ?";

    static final String INSERT_MODEL =
            "INSERT INTO ai_model (" + MODEL_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    static final String UPDATE_MODEL = "UPDATE ai_model SET provider_id = ?, model_type = ?, model_name = ?,"
            + " display_name = ?, default_params = ?, ext_data = ?, sort_order = ?, enabled = ?,"
            + " updated_at_epoch_millis = ? WHERE id = ?";

    static final String COUNT_MODEL_PREFERENCES = "SELECT COUNT(*) FROM ai_tenant_model WHERE model_id = ?";

    static final String DELETE_MODEL = "DELETE FROM ai_model WHERE id = ?";

    static final String UPDATE_MODEL_SORT = "UPDATE ai_model SET sort_order = ? WHERE id = ?";

    static final String LIST_CREDENTIALS =
            "SELECT " + CREDENTIAL_COLUMNS + " FROM ai_provider_credential WHERE tenant_id = ? ORDER BY provider_id";

    static final String FIND_CREDENTIAL =
            "SELECT " + CREDENTIAL_COLUMNS + " FROM ai_provider_credential WHERE tenant_id = ? AND provider_id = ?";

    static final String INSERT_CREDENTIAL = "INSERT INTO ai_provider_credential (tenant_id, provider_id,"
            + " sealed_value, key_version, created_at_epoch_millis, updated_at_epoch_millis)"
            + " VALUES (?, ?, ?, ?, ?, ?)";

    static final String UPDATE_CREDENTIAL = "UPDATE ai_provider_credential SET sealed_value = ?,"
            + " key_version = ?, updated_at_epoch_millis = ? WHERE tenant_id = ? AND provider_id = ?";

    static final String DELETE_CREDENTIAL =
            "DELETE FROM ai_provider_credential WHERE tenant_id = ? AND provider_id = ?";

    static final String LIST_PREFERENCES =
            "SELECT " + PREFERENCE_COLUMNS + " FROM ai_tenant_model WHERE tenant_id = ? ORDER BY model_id";

    static final String FIND_PREFERENCE =
            "SELECT " + PREFERENCE_COLUMNS + " FROM ai_tenant_model WHERE tenant_id = ? AND model_id = ?";

    static final String CLEAR_DEFAULTS = "UPDATE ai_tenant_model SET is_default = FALSE, default_type = NULL,"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND default_type = ?";

    static final String INSERT_PREFERENCE = "INSERT INTO ai_tenant_model (tenant_id, model_id, enabled,"
            + " is_default, default_type, params_override, created_at_epoch_millis, updated_at_epoch_millis)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    static final String UPDATE_PREFERENCE = "UPDATE ai_tenant_model SET enabled = ?, is_default = ?,"
            + " default_type = ?, params_override = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND model_id = ?";
}
