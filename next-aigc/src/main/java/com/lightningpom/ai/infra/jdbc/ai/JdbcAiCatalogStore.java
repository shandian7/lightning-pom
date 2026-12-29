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
import com.lightningpom.core.ai.AiCatalogConflictException;
import com.lightningpom.core.ai.AiCatalogStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * JDBC adapter for the installation-wide AI catalog and the tenant-owned credentials and preferences.
 *
 * <p>Provider and model statements deliberately have no tenant predicate. Credential and preference statements
 * belonging to a tenant always bind {@code tenant_id}; the two reference counts used before catalog deletion are
 * intentionally installation-wide because any tenant's row can prevent a delete.
 */
public class JdbcAiCatalogStore implements AiCatalogStore {

    private static final RowMapper<Provider> PROVIDER_MAPPER = JdbcAiCatalogMapping::mapProvider;
    private static final RowMapper<Model> MODEL_MAPPER = JdbcAiCatalogMapping::mapModel;
    private static final RowMapper<Credential> CREDENTIAL_MAPPER = JdbcAiCatalogMapping::mapCredential;
    private static final RowMapper<Preference> PREFERENCE_MAPPER = JdbcAiCatalogMapping::mapPreference;

    private final JdbcTemplate jdbc;

    public JdbcAiCatalogStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Provider> listProviders() {
        return jdbc.query(JdbcAiCatalogSql.LIST_PROVIDERS, PROVIDER_MAPPER);
    }

    @Override
    public Optional<Provider> findProvider(UUID id) {
        return jdbc.query(JdbcAiCatalogSql.FIND_PROVIDER, PROVIDER_MAPPER, id.toString()).stream()
                .findFirst();
    }

    @Override
    public void createProvider(Provider provider) {
        try {
            jdbc.update(
                    JdbcAiCatalogSql.INSERT_PROVIDER,
                    provider.id().toString(),
                    provider.providerCode(),
                    provider.name(),
                    provider.logoKey(),
                    provider.baseUrl(),
                    JdbcAiCatalogMapping.encodeCapabilities(provider.capabilities()),
                    provider.sortOrder(),
                    provider.enabled(),
                    provider.createdAt().toEpochMilli(),
                    provider.updatedAt().toEpochMilli());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolation(e)) {
                throw new AiCatalogConflictException("AI provider code already exists: " + provider.providerCode(), e);
            }
            throw e;
        }
    }

    @Override
    public void updateProvider(Provider provider) {
        try {
            jdbc.update(
                    JdbcAiCatalogSql.UPDATE_PROVIDER,
                    provider.providerCode(),
                    provider.name(),
                    provider.logoKey(),
                    provider.baseUrl(),
                    JdbcAiCatalogMapping.encodeCapabilities(provider.capabilities()),
                    provider.sortOrder(),
                    provider.enabled(),
                    provider.updatedAt().toEpochMilli(),
                    provider.id().toString());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolation(e)) {
                throw new AiCatalogConflictException("AI provider code already exists: " + provider.providerCode(), e);
            }
            throw e;
        }
    }

    @Override
    public int countProviderModels(UUID providerId) {
        return count(JdbcAiCatalogSql.COUNT_PROVIDER_MODELS, providerId);
    }

    @Override
    public int countProviderCredentials(UUID providerId) {
        return count(JdbcAiCatalogSql.COUNT_PROVIDER_CREDENTIALS, providerId);
    }

    @Override
    public boolean deleteProvider(UUID id) {
        if (countProviderModels(id) > 0 || countProviderCredentials(id) > 0) {
            throw new AiCatalogConflictException(
                    "AI provider " + id + " is still referenced by models or credentials; disable it instead", null);
        }
        try {
            return jdbc.update(JdbcAiCatalogSql.DELETE_PROVIDER, id.toString()) > 0;
        } catch (DataAccessException e) {
            if (isDeleteReferenceConflict(e)) {
                throw new AiCatalogConflictException(
                        "AI provider " + id + " is still referenced by models or credentials", e);
            }
            throw e;
        }
    }

    @Override
    public void updateProviderSort(List<UUID> ids) {
        for (int index = 0; index < ids.size(); index++) {
            jdbc.update(
                    JdbcAiCatalogSql.UPDATE_PROVIDER_SORT, index, ids.get(index).toString());
        }
    }

    @Override
    public List<Model> listModels(UUID providerId, String modelType) {
        String provider = providerId == null ? null : providerId.toString();
        return jdbc.query(JdbcAiCatalogSql.LIST_MODELS, MODEL_MAPPER, provider, provider, modelType, modelType);
    }

    @Override
    public Optional<Model> findModel(UUID id) {
        return jdbc.query(JdbcAiCatalogSql.FIND_MODEL, MODEL_MAPPER, id.toString()).stream()
                .findFirst();
    }

    @Override
    public void createModel(Model model) {
        try {
            jdbc.update(
                    JdbcAiCatalogSql.INSERT_MODEL,
                    model.id().toString(),
                    model.providerId().toString(),
                    model.modelType(),
                    model.modelName(),
                    model.displayName(),
                    JdbcAiCatalogMapping.encodeMap(model.defaultParams()),
                    JdbcAiCatalogMapping.encodeMap(model.extData()),
                    model.sortOrder(),
                    model.enabled(),
                    model.createdAt().toEpochMilli(),
                    model.updatedAt().toEpochMilli());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolation(e)) {
                throw modelConflict(model, e);
            }
            throw e;
        }
    }

    @Override
    public void updateModel(Model model) {
        try {
            jdbc.update(
                    JdbcAiCatalogSql.UPDATE_MODEL,
                    model.providerId().toString(),
                    model.modelType(),
                    model.modelName(),
                    model.displayName(),
                    JdbcAiCatalogMapping.encodeMap(model.defaultParams()),
                    JdbcAiCatalogMapping.encodeMap(model.extData()),
                    model.sortOrder(),
                    model.enabled(),
                    model.updatedAt().toEpochMilli(),
                    model.id().toString());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolation(e)) {
                throw modelConflict(model, e);
            }
            throw e;
        }
    }

    @Override
    public int countModelPreferences(UUID modelId) {
        return count(JdbcAiCatalogSql.COUNT_MODEL_PREFERENCES, modelId);
    }

    @Override
    public boolean deleteModel(UUID id) {
        if (countModelPreferences(id) > 0) {
            throw new AiCatalogConflictException(
                    "AI model " + id + " is still referenced by tenant preferences; disable it instead", null);
        }
        try {
            return jdbc.update(JdbcAiCatalogSql.DELETE_MODEL, id.toString()) > 0;
        } catch (DataAccessException e) {
            if (isDeleteReferenceConflict(e)) {
                throw new AiCatalogConflictException(
                        "AI model " + id + " is still referenced by tenant preferences", e);
            }
            throw e;
        }
    }

    @Override
    public void updateModelSort(List<UUID> ids) {
        for (int index = 0; index < ids.size(); index++) {
            jdbc.update(
                    JdbcAiCatalogSql.UPDATE_MODEL_SORT, index, ids.get(index).toString());
        }
    }

    @Override
    public List<Credential> listCredentials(TenantId tenant) {
        return jdbc.query(JdbcAiCatalogSql.LIST_CREDENTIALS, CREDENTIAL_MAPPER, tenant.toString());
    }

    @Override
    public Optional<Credential> findCredential(TenantId tenant, UUID providerId) {
        return jdbc
                .query(JdbcAiCatalogSql.FIND_CREDENTIAL, CREDENTIAL_MAPPER, tenant.toString(), providerId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public void saveCredential(Credential credential) {
        String tenant = credential.tenant().toString();
        String provider = credential.providerId().toString();
        String sealed = credential.sealed().ciphertext();
        int keyVersion = credential.sealed().keyVersion();
        long updatedAt = credential.updatedAt().toEpochMilli();
        int updated = jdbc.update(JdbcAiCatalogSql.UPDATE_CREDENTIAL, sealed, keyVersion, updatedAt, tenant, provider);
        if (updated > 0) {
            return;
        }
        try {
            jdbc.update(JdbcAiCatalogSql.INSERT_CREDENTIAL, tenant, provider, sealed, keyVersion, updatedAt, updatedAt);
        } catch (DataAccessException e) {
            if (!ConstraintViolations.isUniqueViolation(e)) {
                throw e;
            }
            jdbc.update(JdbcAiCatalogSql.UPDATE_CREDENTIAL, sealed, keyVersion, updatedAt, tenant, provider);
        }
    }

    @Override
    public boolean deleteCredential(TenantId tenant, UUID providerId) {
        return jdbc.update(JdbcAiCatalogSql.DELETE_CREDENTIAL, tenant.toString(), providerId.toString()) > 0;
    }

    @Override
    public List<Preference> listPreferences(TenantId tenant) {
        return jdbc.query(JdbcAiCatalogSql.LIST_PREFERENCES, PREFERENCE_MAPPER, tenant.toString());
    }

    @Override
    public Optional<Preference> findPreference(TenantId tenant, UUID modelId) {
        return jdbc
                .query(JdbcAiCatalogSql.FIND_PREFERENCE, PREFERENCE_MAPPER, tenant.toString(), modelId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public void clearDefaults(TenantId tenant, String modelType) {
        jdbc.update(JdbcAiCatalogSql.CLEAR_DEFAULTS, System.currentTimeMillis(), tenant.toString(), modelType);
    }

    @Override
    public void clearModelDefault(UUID modelId) {
        jdbc.update(JdbcAiCatalogSql.CLEAR_MODEL_DEFAULT, modelId.toString());
    }

    @Override
    public void clearProviderDefaults(UUID providerId) {
        jdbc.update(JdbcAiCatalogSql.CLEAR_PROVIDER_DEFAULTS, providerId.toString());
    }

    @Override
    public void savePreference(Preference preference) {
        String tenant = preference.tenant().toString();
        String model = preference.modelId().toString();
        String params = JdbcAiCatalogMapping.encodeMap(preference.paramsOverride());
        long updatedAt = preference.updatedAt().toEpochMilli();
        int updated = jdbc.update(
                JdbcAiCatalogSql.UPDATE_PREFERENCE,
                preference.enabled(),
                preference.defaultModel(),
                preference.defaultType(),
                params,
                updatedAt,
                tenant,
                model);
        if (updated > 0) {
            return;
        }
        try {
            jdbc.update(
                    JdbcAiCatalogSql.INSERT_PREFERENCE,
                    tenant,
                    model,
                    preference.enabled(),
                    preference.defaultModel(),
                    preference.defaultType(),
                    params,
                    updatedAt,
                    updatedAt);
        } catch (DataAccessException e) {
            if (!ConstraintViolations.isUniqueViolation(e)) {
                throw e;
            }
            // A concurrent writer may have inserted this exact (tenant, model) row. Re-run the conditional
            // update; a unique conflict on (tenant, default_type) must not be mistaken for that race.
            int raced = jdbc.update(
                    JdbcAiCatalogSql.UPDATE_PREFERENCE,
                    preference.enabled(),
                    preference.defaultModel(),
                    preference.defaultType(),
                    params,
                    updatedAt,
                    tenant,
                    model);
            if (raced == 0) {
                throw new AiCatalogConflictException(
                        "another model of this type is already the default for tenant " + tenant, e);
            }
        }
    }

    private int count(String sql, UUID id) {
        Integer count = jdbc.queryForObject(sql, Integer.class, id.toString());
        return count == null ? 0 : count;
    }

    private static AiCatalogConflictException modelConflict(Model model, DataAccessException cause) {
        return new AiCatalogConflictException(
                "AI model already exists for provider " + model.providerId() + ": " + model.modelType() + "/"
                        + model.modelName(),
                cause);
    }

    /**
     * A delete has no row values that could violate a check or unique constraint, so Spring's translated integrity
     * exception and the engine-specific foreign-key refusals both mean that a dependent row still references the
     * catalog entry. Connection and other data-access failures are deliberately not relabelled as conflicts.
     */
    private static boolean isDeleteReferenceConflict(DataAccessException failure) {
        if (failure instanceof DataIntegrityViolationException) {
            return true;
        }
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof SQLException sql) {
                if ("23503".equals(sql.getSQLState()) || Set.of(1451, 1452).contains(sql.getErrorCode())) {
                    return true;
                }
                String message = sql.getMessage();
                if (message != null && message.toLowerCase(Locale.ROOT).contains("foreign key")) {
                    return true;
                }
            }
        }
        return false;
    }
}
