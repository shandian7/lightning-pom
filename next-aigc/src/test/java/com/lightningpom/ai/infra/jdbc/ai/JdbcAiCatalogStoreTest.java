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

import static com.lightningpom.core.ai.AiCatalogStore.Credential;
import static com.lightningpom.core.ai.AiCatalogStore.Model;
import static com.lightningpom.core.ai.AiCatalogStore.Preference;
import static com.lightningpom.core.ai.AiCatalogStore.Provider;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.ai.AiCatalogConflictException;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;

class JdbcAiCatalogStoreTest {
    private static final Instant NOW = Instant.parse("2026-12-07T00:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void credentialAndPreferenceRoundTripWithoutReturningPlaintext(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("ai.db"))) {
            JdbcAiCatalogStore store = new JdbcAiCatalogStore(fixture.jdbc());
            Provider provider = provider();
            Model model = model(provider.id(), "gpt-4o-mini");
            store.createProvider(provider);
            store.createModel(model);
            store.saveCredential(
                    new Credential(TENANT, provider.id(), new SealedSecret("v1:nonce:ciphertext", 1), NOW));
            store.savePreference(new Preference(TENANT, model.id(), true, true, "CHAT", Map.of(), NOW));

            Credential credential = store.findCredential(TENANT, provider.id()).orElseThrow();
            Preference preference = store.findPreference(TENANT, model.id()).orElseThrow();
            assertEquals("v1:nonce:ciphertext", credential.sealed().ciphertext());
            assertEquals(1, credential.sealed().keyVersion());
            assertTrue(preference.enabled());
            assertTrue(preference.defaultModel());
            assertEquals("CHAT", preference.defaultType());
            String raw = fixture.jdbc()
                    .queryForObject(
                            "SELECT sealed_value FROM ai_provider_credential WHERE provider_id = ?",
                            String.class,
                            provider.id().toString());
            assertFalse(raw.contains("sk-plaintext"));
        }
    }

    @Test
    void deletingReferencedCatalogRowsIsAConflict(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("ai.db"))) {
            JdbcAiCatalogStore store = new JdbcAiCatalogStore(fixture.jdbc());
            Provider provider = provider();
            Model model = model(provider.id(), "gpt-4o-mini");
            store.createProvider(provider);
            store.createModel(model);
            store.savePreference(new Preference(TENANT, model.id(), true, false, null, Map.of(), NOW));

            assertThrows(AiCatalogConflictException.class, () -> store.deleteModel(model.id()));
            assertThrows(AiCatalogConflictException.class, () -> store.deleteProvider(provider.id()));
        }
    }

    @Test
    void oneDefaultPerTenantAndTypeIsEnforcedByTheEngine(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("ai.db"))) {
            JdbcAiCatalogStore store = new JdbcAiCatalogStore(fixture.jdbc());
            Provider provider = provider();
            Model first = model(provider.id(), "gpt-4o-mini");
            Model second = model(provider.id(), "gpt-4o");
            store.createProvider(provider);
            store.createModel(first);
            store.createModel(second);
            store.savePreference(new Preference(TENANT, first.id(), true, true, "CHAT", Map.of(), NOW));

            assertThrows(
                    RuntimeException.class,
                    () -> store.savePreference(new Preference(TENANT, second.id(), true, true, "CHAT", Map.of(), NOW)));

            store.clearDefaults(TENANT, "CHAT");
            store.savePreference(new Preference(TENANT, second.id(), true, true, "CHAT", Map.of(), NOW));
            assertFalse(store.findPreference(TENANT, first.id()).orElseThrow().defaultModel());
            assertTrue(store.findPreference(TENANT, second.id()).orElseThrow().defaultModel());
        }
    }

    @Test
    void catalogCrudSortingUpdatesAndUnreferencedDeletesRoundTrip(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("ai-crud.db"))) {
            JdbcAiCatalogStore store = new JdbcAiCatalogStore(fixture.jdbc());
            Provider first = provider();
            Provider second = new Provider(
                    UUID.randomUUID(),
                    "acme",
                    "Acme",
                    "logo",
                    "https://models.example.com/v1",
                    List.of("EMBEDDING"),
                    1,
                    false,
                    NOW,
                    NOW);
            store.createProvider(first);
            store.createProvider(second);
            assertThrows(AiCatalogConflictException.class, () -> store.createProvider(first));
            assertEquals(2, store.listProviders().size());
            assertEquals(
                    first.id(), store.findProvider(first.id()).orElseThrow().id());
            assertTrue(store.findProvider(UUID.randomUUID()).isEmpty());

            Provider renamed = new Provider(
                    first.id(),
                    first.providerCode(),
                    "OpenAI renamed",
                    null,
                    first.baseUrl(),
                    first.capabilities(),
                    4,
                    false,
                    NOW,
                    NOW.plusSeconds(1));
            store.updateProvider(renamed);
            assertEquals(
                    "OpenAI renamed",
                    store.findProvider(first.id()).orElseThrow().name());
            store.updateProviderSort(List.of(second.id(), first.id()));

            Model model = model(first.id(), "gpt-4o-mini");
            store.createModel(model);
            assertThrows(AiCatalogConflictException.class, () -> store.createModel(model));
            assertEquals(1, store.countProviderModels(first.id()));
            assertEquals(1, store.listModels(first.id(), "CHAT").size());
            assertEquals(1, store.listModels(null, "CHAT").size());
            assertTrue(store.listModels(null, "EMBEDDING").isEmpty());
            assertEquals(model.id(), store.findModel(model.id()).orElseThrow().id());
            Model changed = new Model(
                    model.id(),
                    model.providerId(),
                    model.modelType(),
                    "gpt-4o",
                    "GPT-4o",
                    Map.of("temperature", 0),
                    Map.of("vendor", true),
                    3,
                    false,
                    NOW,
                    NOW.plusSeconds(2));
            store.updateModel(changed);
            assertEquals("gpt-4o", store.findModel(model.id()).orElseThrow().modelName());
            assertEquals(3, store.findModel(model.id()).orElseThrow().sortOrder());
            store.updateModelSort(List.of(model.id()));

            store.clearModelDefault(model.id());
            store.clearProviderDefaults(first.id());
            assertEquals(0, store.countModelPreferences(model.id()));
            assertTrue(store.deleteModel(model.id()));
            assertFalse(store.deleteModel(model.id()));
            assertTrue(store.deleteProvider(first.id()));
            assertFalse(store.deleteProvider(first.id()));
            assertEquals(0, store.countProviderCredentials(first.id()));
        }
    }

    @Test
    void credentialUpdatesDeletionAndCrossTenantIsolation(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("ai-credentials.db"))) {
            JdbcAiCatalogStore store = new JdbcAiCatalogStore(fixture.jdbc());
            Provider provider = provider();
            store.createProvider(provider);
            store.saveCredential(new Credential(TENANT, provider.id(), new SealedSecret("v1:first", 1), NOW));
            store.saveCredential(
                    new Credential(TENANT, provider.id(), new SealedSecret("v1:second", 2), NOW.plusSeconds(1)));
            assertEquals(
                    "v1:second",
                    store.findCredential(TENANT, provider.id())
                            .orElseThrow()
                            .sealed()
                            .ciphertext());
            TenantId other = new TenantId(UUID.randomUUID());
            assertTrue(store.listCredentials(other).isEmpty());
            assertTrue(store.findCredential(other, provider.id()).isEmpty());

            Model model = model(provider.id(), "gpt-4o-mini");
            store.createModel(model);
            store.savePreference(new Preference(TENANT, model.id(), true, false, null, Map.of("x", 1), NOW));
            store.savePreference(new Preference(TENANT, model.id(), false, false, null, Map.of(), NOW.plusSeconds(1)));
            assertFalse(store.findPreference(TENANT, model.id()).orElseThrow().enabled());
            assertTrue(store.listPreferences(other).isEmpty());
            assertTrue(store.listPreferences(TENANT).size() == 1);
            assertTrue(store.deleteCredential(TENANT, provider.id()));
            assertFalse(store.deleteCredential(TENANT, provider.id()));
        }
    }

    @Test
    void deleteClassificationAndUnexpectedDataFailuresStayDistinct(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("ai-errors.db"))) {
            JdbcAiCatalogStore store = new JdbcAiCatalogStore(fixture.jdbc());
            Provider provider = provider();
            store.createProvider(provider);
            JdbcTemplate jdbc = fixture.jdbc();

            assertThrows(
                    AiCatalogConflictException.class,
                    () -> store.createProvider(new Provider(
                            UUID.randomUUID(),
                            provider.providerCode(),
                            "duplicate",
                            null,
                            provider.baseUrl(),
                            provider.capabilities(),
                            0,
                            true,
                            NOW,
                            NOW)));
            Provider other = new Provider(
                    UUID.randomUUID(),
                    "acme",
                    "Acme",
                    null,
                    provider.baseUrl(),
                    provider.capabilities(),
                    0,
                    true,
                    NOW,
                    NOW);
            store.createProvider(other);
            assertThrows(
                    AiCatalogConflictException.class,
                    () -> store.updateProvider(new Provider(
                            provider.id(),
                            other.providerCode(),
                            "duplicate",
                            null,
                            provider.baseUrl(),
                            provider.capabilities(),
                            0,
                            true,
                            NOW,
                            NOW)));

            jdbc.execute("CREATE TRIGGER reject_ai_provider_delete BEFORE DELETE ON ai_provider"
                    + " BEGIN SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed'); END");
            assertThrows(AiCatalogConflictException.class, () -> store.deleteProvider(provider.id()));
            jdbc.execute("DROP TRIGGER reject_ai_provider_delete");

            JdbcTemplate failing = new JdbcTemplate(fixture.dataSource()) {
                @Override
                public int update(String sql, Object... args) {
                    if (sql.startsWith("DELETE FROM ai_provider")) {
                        throw new TransientDataAccessResourceException("database unavailable");
                    }
                    return super.update(sql, args);
                }
            };
            assertThrows(
                    TransientDataAccessResourceException.class,
                    () -> new JdbcAiCatalogStore(failing).deleteProvider(provider.id()));

            Model referenced = model(provider.id(), "gpt-4o-mini");
            store.createModel(referenced);
            store.savePreference(new Preference(TENANT, referenced.id(), true, false, null, Map.of(), NOW));
            jdbc.execute("CREATE TRIGGER reject_ai_model_delete BEFORE DELETE ON ai_model"
                    + " BEGIN SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed'); END");
            assertThrows(AiCatalogConflictException.class, () -> store.deleteModel(referenced.id()));
            jdbc.execute("DROP TRIGGER reject_ai_model_delete");

            JdbcTemplate race = new JdbcTemplate(fixture.dataSource()) {
                @Override
                public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
                    if (sql.startsWith("SELECT COUNT(*) FROM ai_model")
                            || sql.startsWith("SELECT COUNT(*) FROM ai_provider")) {
                        return requiredType.cast(0);
                    }
                    return super.queryForObject(sql, requiredType, args);
                }
            };
            JdbcAiCatalogStore racingStore = new JdbcAiCatalogStore(race);
            jdbc.execute("CREATE TRIGGER reject_ai_model_delete BEFORE DELETE ON ai_model"
                    + " BEGIN SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed'); END");
            jdbc.execute("CREATE TRIGGER reject_ai_provider_delete BEFORE DELETE ON ai_provider"
                    + " BEGIN SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed'); END");
            assertThrows(AiCatalogConflictException.class, () -> racingStore.deleteModel(referenced.id()));
            assertThrows(AiCatalogConflictException.class, () -> racingStore.deleteProvider(provider.id()));
        }
    }

    @Test
    void emptyCatalogJsonAndNullCountsUseTheirDocumentedDefaults(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("ai-empty-json.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            JdbcAiCatalogStore store = new JdbcAiCatalogStore(jdbc);
            Provider provider = new Provider(
                    UUID.randomUUID(),
                    "empty",
                    "Empty",
                    null,
                    "https://models.example.com/v1",
                    List.of(),
                    0,
                    true,
                    NOW,
                    NOW);
            Model model = model(provider.id(), "empty-model");
            store.createProvider(provider);
            store.createModel(model);

            jdbc.update(
                    "UPDATE ai_provider SET capabilities = '' WHERE id = ?",
                    provider.id().toString());
            jdbc.update(
                    "UPDATE ai_model SET default_params = '', ext_data = '' WHERE id = ?",
                    model.id().toString());
            assertTrue(store.findProvider(provider.id())
                    .orElseThrow()
                    .capabilities()
                    .isEmpty());
            assertTrue(store.findModel(model.id()).orElseThrow().defaultParams().isEmpty());
            assertTrue(store.findModel(model.id()).orElseThrow().extData().isEmpty());

            JdbcTemplate nullCount = new JdbcTemplate(fixture.dataSource()) {
                @Override
                public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
                    if (sql.startsWith("SELECT COUNT(*)")) {
                        return null;
                    }
                    return super.queryForObject(sql, requiredType, args);
                }
            };
            assertEquals(0, new JdbcAiCatalogStore(nullCount).countProviderModels(provider.id()));
        }
    }

    @Test
    void unexpectedWriteFailuresAreNotRelabelledAsCatalogConflicts(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("ai-write-errors.db"))) {
            JdbcTemplate failing = new JdbcTemplate(fixture.dataSource()) {
                @Override
                public int update(String sql, Object... args) {
                    if (sql.startsWith("INSERT INTO ai_provider")
                            || sql.startsWith("UPDATE ai_provider")
                            || sql.startsWith("INSERT INTO ai_model")
                            || sql.startsWith("UPDATE ai_model")
                            || sql.startsWith("INSERT INTO ai_tenant_model")) {
                        throw new TransientDataAccessResourceException("database unavailable");
                    }
                    return super.update(sql, args);
                }
            };
            JdbcAiCatalogStore store = new JdbcAiCatalogStore(failing);
            Provider provider = provider();
            Model model = model(provider.id(), "gpt-4o-mini");

            assertThrows(TransientDataAccessResourceException.class, () -> store.createProvider(provider));
            assertThrows(TransientDataAccessResourceException.class, () -> store.updateProvider(provider));
            assertThrows(TransientDataAccessResourceException.class, () -> store.createModel(model));
            assertThrows(TransientDataAccessResourceException.class, () -> store.updateModel(model));
            assertThrows(
                    TransientDataAccessResourceException.class,
                    () -> store.savePreference(new Preference(TENANT, model.id(), true, false, null, Map.of(), NOW)));
        }
    }

    private static Provider provider() {
        return new Provider(
                UUID.randomUUID(),
                "openai",
                "OpenAI",
                null,
                "https://api.openai.com/v1",
                List.of("CHAT", "EMBEDDING"),
                0,
                true,
                NOW,
                NOW);
    }

    private static Model model(UUID providerId, String name) {
        return new Model(UUID.randomUUID(), providerId, "CHAT", name, name, Map.of(), Map.of(), 0, true, NOW, NOW);
    }
}
