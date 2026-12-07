package com.lightningpom.infra.jdbc.ai;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.ai.AiCatalogConflictException;
import com.lightningpom.core.ai.AiCatalogStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.infra.jdbc.ConstraintViolations;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * JDBC adapter for the installation-wide AI catalog and the tenant-owned credentials and preferences.
 *
 * <p>Provider and model statements deliberately have no tenant predicate. Credential and preference statements
 * belonging to a tenant always bind {@code tenant_id}; the two reference counts used before catalog deletion are
 * intentionally installation-wide because any tenant's row can prevent a delete.
 */
public class JdbcAiCatalogStore implements AiCatalogStore {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<List<String>>() {};
    private static final TypeReference<Map<String, Object>> OBJECT_MAP = new TypeReference<Map<String, Object>>() {};

    private static final String PROVIDER_COLUMNS = "id, provider_code, name, logo_key, base_url, capabilities,"
            + " sort_order, enabled, created_at_epoch_millis, updated_at_epoch_millis";

    private static final String MODEL_COLUMNS = "id, provider_id, model_type, model_name, display_name,"
            + " default_params, ext_data, sort_order, enabled, created_at_epoch_millis, updated_at_epoch_millis";

    private static final String CREDENTIAL_COLUMNS =
            "tenant_id, provider_id, sealed_value, key_version, updated_at_epoch_millis";

    private static final String PREFERENCE_COLUMNS =
            "tenant_id, model_id, enabled, is_default, default_type," + " params_override, updated_at_epoch_millis";

    private static final String LIST_PROVIDERS =
            "SELECT " + PROVIDER_COLUMNS + " FROM ai_provider ORDER BY sort_order, name";

    private static final String FIND_PROVIDER = "SELECT " + PROVIDER_COLUMNS + " FROM ai_provider WHERE id = ?";

    private static final String INSERT_PROVIDER =
            "INSERT INTO ai_provider (" + PROVIDER_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String UPDATE_PROVIDER = "UPDATE ai_provider SET provider_code = ?, name = ?, logo_key = ?,"
            + " base_url = ?, capabilities = ?, sort_order = ?, enabled = ?, updated_at_epoch_millis = ?"
            + " WHERE id = ?";

    private static final String COUNT_PROVIDER_MODELS = "SELECT COUNT(*) FROM ai_model WHERE provider_id = ?";

    private static final String COUNT_PROVIDER_CREDENTIALS =
            "SELECT COUNT(*) FROM ai_provider_credential WHERE provider_id = ?";

    private static final String DELETE_PROVIDER = "DELETE FROM ai_provider WHERE id = ?";

    private static final String CLEAR_MODEL_DEFAULT = "UPDATE ai_tenant_model SET enabled = FALSE,"
            + " is_default = FALSE, default_type = NULL WHERE model_id = ?";

    private static final String CLEAR_PROVIDER_DEFAULTS = "UPDATE ai_tenant_model SET enabled = FALSE,"
            + " is_default = FALSE, default_type = NULL WHERE model_id IN"
            + " (SELECT id FROM ai_model WHERE provider_id = ?)";

    private static final String UPDATE_PROVIDER_SORT = "UPDATE ai_provider SET sort_order = ? WHERE id = ?";

    private static final String LIST_MODELS = "SELECT " + MODEL_COLUMNS + " FROM ai_model"
            + " WHERE (? IS NULL OR provider_id = ?) AND (? IS NULL OR model_type = ?)"
            + " ORDER BY provider_id, sort_order, model_name";

    private static final String FIND_MODEL = "SELECT " + MODEL_COLUMNS + " FROM ai_model WHERE id = ?";

    private static final String INSERT_MODEL =
            "INSERT INTO ai_model (" + MODEL_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String UPDATE_MODEL = "UPDATE ai_model SET provider_id = ?, model_type = ?, model_name = ?,"
            + " display_name = ?, default_params = ?, ext_data = ?, sort_order = ?, enabled = ?,"
            + " updated_at_epoch_millis = ? WHERE id = ?";

    private static final String COUNT_MODEL_PREFERENCES = "SELECT COUNT(*) FROM ai_tenant_model WHERE model_id = ?";

    private static final String DELETE_MODEL = "DELETE FROM ai_model WHERE id = ?";

    private static final String UPDATE_MODEL_SORT = "UPDATE ai_model SET sort_order = ? WHERE id = ?";

    private static final String LIST_CREDENTIALS =
            "SELECT " + CREDENTIAL_COLUMNS + " FROM ai_provider_credential WHERE tenant_id = ? ORDER BY provider_id";

    private static final String FIND_CREDENTIAL =
            "SELECT " + CREDENTIAL_COLUMNS + " FROM ai_provider_credential WHERE tenant_id = ? AND provider_id = ?";

    private static final String INSERT_CREDENTIAL = "INSERT INTO ai_provider_credential (tenant_id, provider_id,"
            + " sealed_value, key_version, created_at_epoch_millis, updated_at_epoch_millis)"
            + " VALUES (?, ?, ?, ?, ?, ?)";

    private static final String UPDATE_CREDENTIAL = "UPDATE ai_provider_credential SET sealed_value = ?,"
            + " key_version = ?, updated_at_epoch_millis = ? WHERE tenant_id = ? AND provider_id = ?";

    private static final String DELETE_CREDENTIAL =
            "DELETE FROM ai_provider_credential WHERE tenant_id = ? AND provider_id = ?";

    private static final String LIST_PREFERENCES =
            "SELECT " + PREFERENCE_COLUMNS + " FROM ai_tenant_model WHERE tenant_id = ? ORDER BY model_id";

    private static final String FIND_PREFERENCE =
            "SELECT " + PREFERENCE_COLUMNS + " FROM ai_tenant_model WHERE tenant_id = ? AND model_id = ?";

    private static final String CLEAR_DEFAULTS = "UPDATE ai_tenant_model SET is_default = FALSE, default_type = NULL,"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND default_type = ?";

    private static final String INSERT_PREFERENCE = "INSERT INTO ai_tenant_model (tenant_id, model_id, enabled,"
            + " is_default, default_type, params_override, created_at_epoch_millis, updated_at_epoch_millis)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String UPDATE_PREFERENCE = "UPDATE ai_tenant_model SET enabled = ?, is_default = ?,"
            + " default_type = ?, params_override = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND model_id = ?";

    private static final RowMapper<Provider> PROVIDER_MAPPER = JdbcAiCatalogStore::mapProvider;
    private static final RowMapper<Model> MODEL_MAPPER = JdbcAiCatalogStore::mapModel;
    private static final RowMapper<Credential> CREDENTIAL_MAPPER = JdbcAiCatalogStore::mapCredential;
    private static final RowMapper<Preference> PREFERENCE_MAPPER = JdbcAiCatalogStore::mapPreference;

    private final JdbcTemplate jdbc;

    public JdbcAiCatalogStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Provider> listProviders() {
        return jdbc.query(LIST_PROVIDERS, PROVIDER_MAPPER);
    }

    @Override
    public Optional<Provider> findProvider(UUID id) {
        return jdbc.query(FIND_PROVIDER, PROVIDER_MAPPER, id.toString()).stream()
                .findFirst();
    }

    @Override
    public void createProvider(Provider provider) {
        try {
            jdbc.update(
                    INSERT_PROVIDER,
                    provider.id().toString(),
                    provider.providerCode(),
                    provider.name(),
                    provider.logoKey(),
                    provider.baseUrl(),
                    encodeCapabilities(provider.capabilities()),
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
                    UPDATE_PROVIDER,
                    provider.providerCode(),
                    provider.name(),
                    provider.logoKey(),
                    provider.baseUrl(),
                    encodeCapabilities(provider.capabilities()),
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
        return count(COUNT_PROVIDER_MODELS, providerId);
    }

    @Override
    public int countProviderCredentials(UUID providerId) {
        return count(COUNT_PROVIDER_CREDENTIALS, providerId);
    }

    @Override
    public boolean deleteProvider(UUID id) {
        if (countProviderModels(id) > 0 || countProviderCredentials(id) > 0) {
            throw new AiCatalogConflictException(
                    "AI provider " + id + " is still referenced by models or credentials; disable it instead", null);
        }
        try {
            return jdbc.update(DELETE_PROVIDER, id.toString()) > 0;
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
            jdbc.update(UPDATE_PROVIDER_SORT, index, ids.get(index).toString());
        }
    }

    @Override
    public List<Model> listModels(UUID providerId, String modelType) {
        String provider = providerId == null ? null : providerId.toString();
        return jdbc.query(LIST_MODELS, MODEL_MAPPER, provider, provider, modelType, modelType);
    }

    @Override
    public Optional<Model> findModel(UUID id) {
        return jdbc.query(FIND_MODEL, MODEL_MAPPER, id.toString()).stream().findFirst();
    }

    @Override
    public void createModel(Model model) {
        try {
            jdbc.update(
                    INSERT_MODEL,
                    model.id().toString(),
                    model.providerId().toString(),
                    model.modelType(),
                    model.modelName(),
                    model.displayName(),
                    encodeMap(model.defaultParams()),
                    encodeMap(model.extData()),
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
                    UPDATE_MODEL,
                    model.providerId().toString(),
                    model.modelType(),
                    model.modelName(),
                    model.displayName(),
                    encodeMap(model.defaultParams()),
                    encodeMap(model.extData()),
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
        return count(COUNT_MODEL_PREFERENCES, modelId);
    }

    @Override
    public boolean deleteModel(UUID id) {
        if (countModelPreferences(id) > 0) {
            throw new AiCatalogConflictException(
                    "AI model " + id + " is still referenced by tenant preferences; disable it instead", null);
        }
        try {
            return jdbc.update(DELETE_MODEL, id.toString()) > 0;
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
            jdbc.update(UPDATE_MODEL_SORT, index, ids.get(index).toString());
        }
    }

    @Override
    public List<Credential> listCredentials(TenantId tenant) {
        return jdbc.query(LIST_CREDENTIALS, CREDENTIAL_MAPPER, tenant.toString());
    }

    @Override
    public Optional<Credential> findCredential(TenantId tenant, UUID providerId) {
        return jdbc.query(FIND_CREDENTIAL, CREDENTIAL_MAPPER, tenant.toString(), providerId.toString()).stream()
                .findFirst();
    }

    @Override
    public void saveCredential(Credential credential) {
        String tenant = credential.tenant().toString();
        String provider = credential.providerId().toString();
        String sealed = credential.sealed().ciphertext();
        int keyVersion = credential.sealed().keyVersion();
        long updatedAt = credential.updatedAt().toEpochMilli();
        int updated = jdbc.update(UPDATE_CREDENTIAL, sealed, keyVersion, updatedAt, tenant, provider);
        if (updated > 0) {
            return;
        }
        try {
            jdbc.update(INSERT_CREDENTIAL, tenant, provider, sealed, keyVersion, updatedAt, updatedAt);
        } catch (DataAccessException e) {
            if (!ConstraintViolations.isUniqueViolation(e)) {
                throw e;
            }
            jdbc.update(UPDATE_CREDENTIAL, sealed, keyVersion, updatedAt, tenant, provider);
        }
    }

    @Override
    public boolean deleteCredential(TenantId tenant, UUID providerId) {
        return jdbc.update(DELETE_CREDENTIAL, tenant.toString(), providerId.toString()) > 0;
    }

    @Override
    public List<Preference> listPreferences(TenantId tenant) {
        return jdbc.query(LIST_PREFERENCES, PREFERENCE_MAPPER, tenant.toString());
    }

    @Override
    public Optional<Preference> findPreference(TenantId tenant, UUID modelId) {
        return jdbc.query(FIND_PREFERENCE, PREFERENCE_MAPPER, tenant.toString(), modelId.toString()).stream()
                .findFirst();
    }

    @Override
    public void clearDefaults(TenantId tenant, String modelType) {
        jdbc.update(CLEAR_DEFAULTS, System.currentTimeMillis(), tenant.toString(), modelType);
    }

    @Override
    public void clearModelDefault(UUID modelId) {
        jdbc.update(CLEAR_MODEL_DEFAULT, modelId.toString());
    }

    @Override
    public void clearProviderDefaults(UUID providerId) {
        jdbc.update(CLEAR_PROVIDER_DEFAULTS, providerId.toString());
    }

    @Override
    public void savePreference(Preference preference) {
        String tenant = preference.tenant().toString();
        String model = preference.modelId().toString();
        String params = encodeMap(preference.paramsOverride());
        long updatedAt = preference.updatedAt().toEpochMilli();
        int updated = jdbc.update(
                UPDATE_PREFERENCE,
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
                    INSERT_PREFERENCE,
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
                    UPDATE_PREFERENCE,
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
                if ("23503".equals(sql.getSQLState()) || sql.getErrorCode() == 1451 || sql.getErrorCode() == 1452) {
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

    private static Provider mapProvider(ResultSet rs, int rowNum) throws SQLException {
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

    private static Model mapModel(ResultSet rs, int rowNum) throws SQLException {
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

    private static Credential mapCredential(ResultSet rs, int rowNum) throws SQLException {
        return new Credential(
                TenantId.parse(rs.getString("tenant_id")),
                UUID.fromString(rs.getString("provider_id")),
                new SealedSecret(rs.getString("sealed_value"), rs.getInt("key_version")),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
    }

    private static Preference mapPreference(ResultSet rs, int rowNum) throws SQLException {
        return new Preference(
                TenantId.parse(rs.getString("tenant_id")),
                UUID.fromString(rs.getString("model_id")),
                rs.getBoolean("enabled"),
                rs.getBoolean("is_default"),
                rs.getString("default_type"),
                decodeMap(rs.getString("params_override")),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
    }

    private static String encodeCapabilities(List<String> capabilities) {
        if (capabilities == null || capabilities.isEmpty()) {
            return "[]";
        }
        return JSON.writeValueAsString(capabilities);
    }

    private static String encodeMap(Map<String, Object> values) {
        if (values == null || values.isEmpty()) {
            return "{}";
        }
        return JSON.writeValueAsString(values);
    }

    private static List<String> decodeCapabilities(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return JSON.readValue(json, STRING_LIST);
    }

    private static Map<String, Object> decodeMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        return JSON.readValue(json, OBJECT_MAP);
    }
}
