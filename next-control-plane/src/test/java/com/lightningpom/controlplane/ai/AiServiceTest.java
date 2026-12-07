package com.lightningpom.controlplane.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class AiServiceTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static final String BASE = "https://api.openai.com/v1";

    @Test
    void masksTheKeyAndKeepsTheDeploymentBaseUrlAsDefault() {
        RecordingAudit audit = new RecordingAudit();
        AiService service = service(Map.of(AiProperties.API_KEY_VARIABLE, "sk-secret-1234"), audit, false);

        AiService.ConfigView view = service.config(owner());

        assertEquals("gpt-4o-mini", view.model());
        assertEquals(BASE, view.baseUrl());
        assertEquals("****1234", view.apiKeyMasked());
        assertTrue(view.tenantOverride());
        assertTrue(audit.events.isEmpty(), "a config read is not a model call");
    }

    @Test
    void configReadWorksBeforeATenantHasStoredAKey() {
        AiService service = service(Map.of(), new RecordingAudit(), false);

        AiService.ConfigView view = service.config(owner());

        assertEquals("****", view.apiKeyMasked());
        assertFalse(view.tenantOverride());
    }

    @Test
    void streamsDeltasAndAuditsOneSuccessfulCall() {
        RecordingAudit audit = new RecordingAudit();
        AiService service = service(Map.of(AiProperties.API_KEY_VARIABLE, "sk-secret-1234"), audit, false);
        List<String> deltas = new ArrayList<>();

        String answer = service.chat(owner(), "hello", false, deltas::add);

        assertEquals("hello back", answer);
        assertEquals(List.of("hello ", "back"), deltas);
        assertEquals(1, audit.events.size());
        AuditEvent event = audit.events.get(0);
        assertEquals("ai.invoke", event.action());
        assertEquals(TENANT, event.tenant());
        assertEquals("tenant", event.target());
        assertTrue(event.detail().contains("status=OK"));
        assertFalse(event.detail().contains("sk-secret"));
        assertFalse(event.detail().contains("hello"));
    }

    @Test
    void auditsAFailedUpstreamCallWithoutLeakingThePrompt() {
        RecordingAudit audit = new RecordingAudit();
        AiService service = service(Map.of(AiProperties.API_KEY_VARIABLE, "sk-secret-1234"), audit, true);

        assertThrows(IllegalStateException.class, () -> service.chat(owner(), "a private prompt", true, _ -> {}));

        assertEquals(1, audit.events.size());
        assertTrue(audit.events.get(0).detail().contains("status=FAILED"));
        assertFalse(audit.events.get(0).detail().contains("private prompt"));
    }

    @Test
    void refusesATenantModelThatIsNotOnTheDeploymentAllowlist() {
        AiService service = service(
                Map.of(
                        AiProperties.API_KEY_VARIABLE,
                        "sk-secret-1234",
                        AiProperties.MODEL_VARIABLE,
                        "some-other-model"),
                new RecordingAudit(),
                false);

        IllegalStateException refused =
                assertThrows(IllegalStateException.class, () -> service.chat(owner(), "hello", false, _ -> {}));
        assertTrue(refused.getMessage().contains("allowlist"));
    }

    @Test
    void allowsEveryMemberToChatButNotToManageTenantModels() {
        AiService service =
                service(Map.of(AiProperties.API_KEY_VARIABLE, "sk-secret-1234"), new RecordingAudit(), false);
        Principal observer = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));

        assertEquals("hello back", service.chat(observer, "hello", false, _ -> {}));
        assertThrows(
                RuntimeException.class,
                () -> RoleBasedAuthorizer.require(observer, Action.MANAGE_TENANT_AI_MODELS, TENANT));
    }

    private static Principal owner() {
        return new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    }

    private static AiService service(Map<String, String> values, RecordingAudit audit, boolean fail) {
        AiProperties properties = new AiProperties(
                List.of(BASE), "gpt-4o-mini", 30, List.of("gpt-4o-mini"), "text-embedding-3-small", List.of());
        TenantVariableResolver resolver = _ -> values;
        AiClient client = new AiClient() {
            @Override
            public String complete(
                    String baseUrl,
                    String apiKey,
                    String model,
                    List<AiChatMessage> messages,
                    boolean structured,
                    Consumer<String> delta) {
                if (fail) throw new IllegalStateException("upstream failed");
                delta.accept("hello ");
                delta.accept("back");
                return "hello back";
            }
        };
        return new AiService(
                properties,
                resolver,
                client,
                audit,
                Clock.fixed(NOW, Clock.systemUTC().getZone()));
    }

    private static final class RecordingAudit implements AuditRecorder {
        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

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
