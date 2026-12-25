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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.controlplane.kb.RecordingAudit;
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
    void echoesLegacyVariablesWhenTheyAreComplete() {
        RecordingAudit audit = new RecordingAudit();
        AiService service = service(
                Map.of(
                        AiProperties.MODEL_VARIABLE,
                        "legacy-model",
                        AiProperties.BASE_URL_VARIABLE,
                        BASE,
                        AiProperties.API_KEY_VARIABLE,
                        "sk-secret-1234"),
                audit,
                false);

        AiService.ConfigView view = service.config(owner());

        assertEquals("legacy-model", view.model());
        assertEquals(BASE, view.baseUrl());
        assertEquals("****1234", view.apiKeyMasked());
        assertTrue(view.tenantOverride());
        assertTrue(audit.events.isEmpty(), "a config read is not a model call");
    }

    @Test
    void aTenantWithOnlyAKeyHasNoUsableConfig() {
        AiService service =
                service(Map.of(AiProperties.API_KEY_VARIABLE, "sk-secret-1234"), new RecordingAudit(), false);

        AiService.ConfigView view = service.config(owner());

        // A key alone is not a configuration: without the model and endpoint variables the source
        // resolves to NONE rather than to some deployment-side default.
        assertNull(view.model());
        assertNull(view.baseUrl());
        assertFalse(view.tenantOverride());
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
        AiService service = service(
                Map.of(
                        AiProperties.MODEL_VARIABLE,
                        "legacy-model",
                        AiProperties.BASE_URL_VARIABLE,
                        BASE,
                        AiProperties.API_KEY_VARIABLE,
                        "sk-secret-1234"),
                audit,
                false);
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
        AiService service = service(
                Map.of(
                        AiProperties.MODEL_VARIABLE,
                        "legacy-model",
                        AiProperties.BASE_URL_VARIABLE,
                        BASE,
                        AiProperties.API_KEY_VARIABLE,
                        "sk-secret-1234"),
                audit,
                true);

        assertThrows(IllegalStateException.class, () -> service.chat(owner(), "a private prompt", true, _ -> {}));

        assertEquals(1, audit.events.size());
        assertTrue(audit.events.get(0).detail().contains("status=FAILED"));
        assertFalse(audit.events.get(0).detail().contains("private prompt"));
    }

    @Test
    void allowsEveryMemberToChatButNotToManageTenantModels() {
        AiService service = service(
                Map.of(
                        AiProperties.MODEL_VARIABLE,
                        "legacy-model",
                        AiProperties.BASE_URL_VARIABLE,
                        BASE,
                        AiProperties.API_KEY_VARIABLE,
                        "sk-secret-1234"),
                new RecordingAudit(),
                false);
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
        AiProperties properties = new AiProperties(30);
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
