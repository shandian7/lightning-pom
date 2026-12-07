package com.lightningpom.controlplane.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.ai.AiCatalogStore.Model;
import com.lightningpom.core.ai.AiCatalogStore.Preference;
import com.lightningpom.core.ai.AiCatalogStore.Provider;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class AiCatalogResolverTest {
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-12-07T00:00:00Z");
    private static final String BASE = "https://api.openai.com/v1";

    @Test
    void prefersDefaultThenOtherUsableCatalogModels() {
        Fixture f = new Fixture(Map.of());
        f.provider();
        Model first = f.model("gpt-4o-mini", 1);
        Model second = f.model("gpt-4o", 2);
        f.key("sk-new-key-1234");
        f.preference(first, true, false);
        f.preference(second, true, true);

        AiService.EffectiveConfig selected = f.service.effective(f.caller, null);
        assertEquals(second.id(), selected.modelId());
        assertEquals("PROVIDER", selected.source());
        assertEquals("sk-new-key-1234", selected.apiKey());
    }

    @Test
    void fallsBackToLegacyWhenCatalogHasNoUsableKey() {
        Fixture f = new Fixture(Map.of(
                AiProperties.API_KEY_VARIABLE, "sk-legacy-1234",
                AiProperties.MODEL_VARIABLE, "gpt-4o"));
        f.provider();
        Model model = f.model("gpt-4o-mini", 1);
        f.preference(model, true, true);

        f.service.chat(f.caller, List.of(new AiChatMessage("user", "hello")), null, false, _ -> {});
        assertEquals("gpt-4o", f.lastModel.get());
        assertEquals("sk-legacy-1234", f.lastKey.get());
    }

    @Test
    void explicitDisabledModelIsRejectedRatherThanSilentlyChanged() {
        Fixture f = new Fixture(Map.of(AiProperties.API_KEY_VARIABLE, "sk-legacy-1234"));
        f.provider();
        Model model = f.model("gpt-4o-mini", 1);
        f.preference(model, false, false);

        assertThrows(
                RuntimeException.class,
                () -> f.service.effective(f.caller, model.id().toString()));
    }

    @Test
    void unavailableConfigIsNotChatAvailable() {
        Fixture f = new Fixture(Map.of());
        assertFalse(f.service.chatAvailable(f.caller));
    }

    private static final class Fixture {
        final InMemoryAiCatalogStore store = new InMemoryAiCatalogStore();
        final Principal caller = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
        final AiService service;
        final UUID providerId = UUID.randomUUID();
        final java.util.concurrent.atomic.AtomicReference<String> lastModel =
                new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<String> lastKey =
                new java.util.concurrent.atomic.AtomicReference<>();

        Fixture(Map<String, String> variables) {
            AiProperties properties = new AiProperties(
                    List.of(BASE),
                    "gpt-4o-mini",
                    30,
                    List.of("gpt-4o-mini", "gpt-4o"),
                    "text-embedding-3-small",
                    List.of());
            AiClient client = new AiClient() {
                @Override
                public String complete(
                        String baseUrl,
                        String apiKey,
                        String model,
                        List<AiChatMessage> messages,
                        boolean structured,
                        Consumer<String> delta) {
                    lastModel.set(model);
                    lastKey.set(apiKey);
                    return "ok";
                }
            };
            service = new AiService(
                    properties,
                    _ -> variables,
                    client,
                    new NoopAudit(),
                    Clock.fixed(NOW, Clock.systemUTC().getZone()),
                    store,
                    new com.lightningpom.core.ai.AiProviderKeyCipher() {
                        @Override
                        public SealedSecret seal(String apiKey) {
                            return new SealedSecret("sealed:" + apiKey, 1);
                        }

                        @Override
                        public String open(SealedSecret sealed) {
                            return sealed.ciphertext().substring("sealed:".length());
                        }
                    });
        }

        void provider() {
            store.providers.add(new Provider(
                    providerId, "openai", "OpenAI", null, BASE, List.of("CHAT", "EMBEDDING"), 0, true, NOW, NOW));
        }

        Model model(String name, int order) {
            Model model = new Model(
                    UUID.randomUUID(), providerId, "CHAT", name, name, Map.of(), Map.of(), order, true, NOW, NOW);
            store.models.add(model);
            return model;
        }

        void key(String value) {
            store.credentials.add(
                    AiCatalogStoreAccess.credential(TENANT, providerId, new SealedSecret("sealed:" + value, 1), NOW));
        }

        void preference(Model model, boolean enabled, boolean isDefault) {
            store.preferences.add(
                    new Preference(TENANT, model.id(), enabled, isDefault, isDefault ? "CHAT" : null, Map.of(), NOW));
        }
    }

    /** Alias keeps the fixture readable without importing the nested Credential type twice. */
    private static final class AiCatalogStoreAccess {
        static com.lightningpom.core.ai.AiCatalogStore.Credential credential(
                TenantId tenant, UUID provider, SealedSecret secret, Instant now) {
            return new com.lightningpom.core.ai.AiCatalogStore.Credential(tenant, provider, secret, now);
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
