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
package com.lightningpom.ai.controlplane.ai;

import static com.lightningpom.core.ai.AiCatalogStore.Credential;
import static com.lightningpom.core.ai.AiCatalogStore.Model;
import static com.lightningpom.core.ai.AiCatalogStore.Preference;
import static com.lightningpom.core.ai.AiCatalogStore.Provider;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.ai.AiCatalogException;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class AiCatalogServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-07T00:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void settingDefaultClearsOldDefaultAndEnablesTarget() {
        InMemoryAiCatalogStore store = new InMemoryAiCatalogStore();
        Provider provider = provider();
        Model first = model(provider.id(), "gpt-4o-mini");
        Model second = model(provider.id(), "gpt-4o");
        store.providers.add(provider);
        store.models.add(first);
        store.models.add(second);
        store.preferences.add(new Preference(TENANT, first.id(), true, true, "CHAT", Map.of(), NOW));
        AiCatalogService service = service(store);
        Principal owner = owner();

        withPermissions(owner, () -> service.preference(owner, second.id(), null, true, Map.of()));

        assertFalse(store.findPreference(TENANT, first.id()).orElseThrow().defaultModel());
        Preference selected = store.findPreference(TENANT, second.id()).orElseThrow();
        assertTrue(selected.defaultModel());
        assertTrue(selected.enabled());
    }

    @Test
    void disablingAModelClearsEveryTenantDefaultAndEnablement() {
        InMemoryAiCatalogStore store = Mockito.spy(new InMemoryAiCatalogStore());
        Provider provider = provider();
        Model model = model(provider.id(), "gpt-4o-mini");
        store.providers.add(provider);
        store.models.add(model);
        store.preferences.add(new Preference(TENANT, model.id(), true, true, "CHAT", Map.of(), NOW));
        AiCatalogService service = service(store);
        Principal platform = owner();

        withPermissions(
                platform,
                true,
                Set.of(),
                () -> service.updateModel(
                        platform,
                        model.id(),
                        new Model(
                                model.id(),
                                model.providerId(),
                                model.modelType(),
                                model.modelName(),
                                model.displayName(),
                                Map.of(),
                                Map.of(),
                                model.sortOrder(),
                                false,
                                NOW,
                                NOW)));

        Preference preference = store.findPreference(TENANT, model.id()).orElseThrow();
        assertFalse(preference.enabled());
        assertFalse(preference.defaultModel());
        Mockito.verify(store).clearModelDefault(model.id());
    }

    @Test
    void ownersSeeOnlyEnabledProvidersWhilePlatformAdminsSeeTheWholeCatalogue() {
        InMemoryAiCatalogStore store = new InMemoryAiCatalogStore();
        Provider enabled = provider();
        Provider disabled = new Provider(
                UUID.randomUUID(),
                "legacy",
                "Legacy Cloud",
                null,
                "https://legacy.example.com/v1",
                List.of("CHAT"),
                1,
                false,
                NOW,
                NOW);
        store.providers.add(enabled);
        store.providers.add(disabled);
        AiCatalogService service = service(store);
        Principal owner = owner();

        withPermissions(owner, false, RoleBasedAuthorizerGrants.owner(), () -> {
            var visible = service.providers(owner);
            assertEquals(1, visible.size());
            assertEquals(enabled.id(), visible.getFirst().id());
        });

        withPermissions(
                owner,
                true,
                Set.of(),
                () -> assertEquals(2, service.providers(owner).size()));
    }

    @Test
    void catalogCrudAndTenantViewsStayConsistentAcrossWrites() {
        InMemoryAiCatalogStore store = new InMemoryAiCatalogStore();
        AiCatalogService service = service(store, testCipher());
        Principal admin = owner();

        withPermissions(admin, true, RoleBasedAuthorizerGrants.owner(), () -> {
            Provider createdProvider = service.createProvider(admin, providerInput());
            Model createdModel = service.createModel(admin, model(createdProvider.id(), "gpt-4o-mini"));
            service.putCredential(admin, createdProvider.id(), " sk-secret ");
            service.preference(admin, createdModel.id(), true, true, Map.of());

            assertEquals(1, service.providers(admin).size());
            assertTrue(service.providers(admin).getFirst().hasCredential());
            assertEquals(1, service.providers(admin).getFirst().selectedModelCount());
            assertEquals(1, service.models(admin, createdProvider.id(), "CHAT").size());
            assertTrue(service.models(admin, createdProvider.id(), "CHAT")
                    .getFirst()
                    .usable());
            Credential credential =
                    store.findCredential(TENANT, createdProvider.id()).orElseThrow();
            assertEquals("v1:sk-secret", credential.sealed().ciphertext());

            Provider disabled = new Provider(
                    createdProvider.id(),
                    "openai",
                    "OpenAI",
                    null,
                    "https://api.openai.com/v1",
                    List.of("CHAT"),
                    0,
                    false,
                    NOW,
                    NOW);
            service.updateProvider(admin, createdProvider.id(), disabled);
            assertFalse(store.findProvider(createdProvider.id()).orElseThrow().enabled());

            Model renamed = new Model(
                    createdModel.id(),
                    createdModel.providerId(),
                    createdModel.modelType(),
                    "gpt-4o",
                    "GPT-4o",
                    Map.of(),
                    Map.of(),
                    2,
                    true,
                    NOW,
                    NOW);
            service.updateModel(admin, createdModel.id(), renamed);
            assertEquals(
                    "gpt-4o", store.findModel(createdModel.id()).orElseThrow().modelName());
            service.sortProviders(admin, List.of(createdProvider.id()));
            service.sortModels(admin, List.of(createdModel.id()), createdProvider.id());
            service.deleteCredential(admin, createdProvider.id());
            service.deleteModel(admin, createdModel.id());
            service.deleteProvider(admin, createdProvider.id());
            assertTrue(store.listProviders().isEmpty());
        });
    }

    @Test
    void invalidCatalogInputsAndNonAdministratorsAreRefused() {
        InMemoryAiCatalogStore store = new InMemoryAiCatalogStore();
        AiCatalogService service = service(store, testCipher());
        Principal admin = owner();
        Provider seeded = provider();
        store.providers.add(seeded);
        store.models.add(model(seeded.id(), "gpt-4o-mini"));

        withPermissions(admin, true, RoleBasedAuthorizerGrants.owner(), () -> {
            assertThrows(IllegalArgumentException.class, () -> service.createProvider(admin, null));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> service.createProvider(
                            admin,
                            new Provider(
                                    null,
                                    "BAD CODE",
                                    "OpenAI",
                                    null,
                                    "https://api.openai.com/v1",
                                    List.of("CHAT"),
                                    0,
                                    true,
                                    NOW,
                                    NOW)));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> service.createProvider(
                            admin,
                            new Provider(
                                    null, "openai", "OpenAI", null, "not-a-url", List.of("CHAT"), 0, true, NOW, NOW)));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> service.createProvider(
                            admin,
                            new Provider(
                                    null,
                                    "openai",
                                    "OpenAI",
                                    null,
                                    "https://api.openai.com/v1",
                                    List.of(),
                                    0,
                                    true,
                                    NOW,
                                    NOW)));
            assertThrows(IllegalArgumentException.class, () -> service.sortProviders(admin, List.of()));
            assertThrows(IllegalArgumentException.class, () -> service.sortModels(admin, List.of(), seeded.id()));
            assertThrows(IllegalArgumentException.class, () -> service.models(admin, null, "VIDEO"));
            assertThrows(AiCatalogException.class, () -> service.models(admin, UUID.randomUUID(), "CHAT"));
            assertThrows(IllegalArgumentException.class, () -> service.putCredential(admin, seeded.id(), "  "));
        });

        withPermissions(
                admin,
                false,
                Set.of(),
                () -> assertThrows(
                        com.lightningpom.core.security.AuthorizationException.class,
                        () -> service.createProvider(admin, providerInput())));
    }

    private static com.lightningpom.ai.core.ai.AiProviderKeyCipher testCipher() {
        return new com.lightningpom.ai.core.ai.AiProviderKeyCipher() {
            @Override
            public SealedSecret seal(String apiKey) {
                return new SealedSecret("v1:" + apiKey, 1);
            }

            @Override
            public String open(SealedSecret sealed) {
                return sealed.ciphertext().substring(3);
            }
        };
    }

    private static AiCatalogService service(InMemoryAiCatalogStore store) {
        return service(store, testCipher());
    }

    private static AiCatalogService service(
            InMemoryAiCatalogStore store, com.lightningpom.ai.core.ai.AiProviderKeyCipher cipher) {
        AiProperties properties = new AiProperties(30);
        UnitOfWork unit = new UnitOfWork() {
            @Override
            public <T> T run(java.util.function.Supplier<T> work) {
                return work.get();
            }

            @Override
            public void run(Runnable work) {
                work.run();
            }
        };
        return new AiCatalogService(
                store,
                cipher,
                properties,
                _ -> Map.of(),
                new NoopAudit(),
                unit,
                Clock.fixed(NOW, Clock.systemUTC().getZone()));
    }

    private static Principal owner() {
        return new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    }

    private static void withPermissions(Principal caller, Runnable work) {
        withPermissions(caller, false, RoleBasedAuthorizerGrants.owner(), work);
    }

    private static void withPermissions(Principal caller, boolean platformAdmin, Set<Action> actions, Runnable work) {
        PermissionSnapshot snapshot = new PermissionSnapshot(
                actions,
                Set.of("ai"),
                Set.of(),
                Map.of(com.lightningpom.core.security.ResourceType.AGENT, ResolvedScope.all()),
                platformAdmin,
                List.of());
        PermissionContext.runWith(snapshot, work);
    }

    private static Provider providerInput() {
        return new Provider(
                null, "openai", "OpenAI", null, "https://api.openai.com/v1", List.of("CHAT"), 0, true, NOW, NOW);
    }

    private static Provider provider() {
        return new Provider(
                UUID.randomUUID(),
                "openai",
                "OpenAI",
                null,
                "https://api.openai.com/v1",
                List.of("CHAT"),
                0,
                true,
                NOW,
                NOW);
    }

    private static Model model(UUID providerId, String name) {
        return new Model(UUID.randomUUID(), providerId, "CHAT", name, name, Map.of(), Map.of(), 0, true, NOW, NOW);
    }

    private static final class RoleBasedAuthorizerGrants {
        static Set<com.lightningpom.core.security.Action> owner() {
            return com.lightningpom.core.security.RoleBasedAuthorizer.grantsOf(Role.OWNER);
        }
    }

    private static final class NoopAudit implements AuditRecorder {
        @Override
        public void append(AuditEvent event) {}

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
