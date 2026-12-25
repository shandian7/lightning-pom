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
package com.lightningpom.observability.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.Role;
import com.lightningpom.observability.core.alert.AlertEvent;
import com.lightningpom.observability.core.alert.AlertEventState;
import com.lightningpom.observability.core.alert.AlertStateStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The channel and event doors over HTTP, on the real SQLite adapter.
 *
 * <p>A channel is a credential, so the boundary claims matter most here: the answer carries an endpoint
 * hint and never the sealed envelope or a decrypted field, a change replaces the whole config, deletion
 * takes it off the list, another tenant neither sees nor deletes it, and the observer role can read but
 * not write. The event list is the same row-scope story on the transition log: own tenant only.
 */
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret"
        })
class AlertChannelsApiTest {

    private static final String DATABASE = "target/alert-channels-api-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static final java.util.UUID ADMIN_ID = java.util.UUID.randomUUID();
    private static final java.util.UUID VIEWER_ID = java.util.UUID.randomUUID();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private TenantStore tenants;

    @Autowired
    private AlertStateStore states;

    @Test
    void aChannelTravelsCreateListUpdateDeleteAndItsSecretNeverLeavesTheBoundary() throws Exception {
        MockHttpSession admin = signedInOwner();
        TenantId first = enterNewTenant(admin, "channel tenant one " + UUID.randomUUID());
        TenantId second = enterNewTenant(admin, "channel tenant two " + UUID.randomUUID());
        select(admin, first);

        MvcResult created = mvc.perform(post("/api/v1/alert-channels")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(channelJson("ops-webhook", "https://hooks.example.com/one", "sign-me-secret")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("ops-webhook"))
                .andExpect(jsonPath("$.kind").value("WEBHOOK"))
                .andExpect(jsonPath("$.provider").value("GENERIC"))
                .andExpect(jsonPath("$.enabled").value(true))
                .andReturn();
        String body = created.getResponse().getContentAsString();
        assertFalse(body.contains("sign-me-secret"), "the signed answer must not carry the signing secret");
        assertFalse(body.contains("sealed") || body.contains("ciphertext"), "no envelope on the wire");
        Matcher id = Pattern.compile("\"id\":\"([0-9a-f-]{36})\"").matcher(body);
        assertTrue(id.find(), "the created channel answer carries its id");
        String channelId = id.group(1);

        mvc.perform(get("/api/v1/alert-channels").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(1));
        mvc.perform(get("/api/v1/alert-channels?q=ops").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));

        mvc.perform(put("/api/v1/alert-channels/" + channelId)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(channelJson("ops-webhook-quiet", "https://hooks.example.com/two", "sign-me-too")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("ops-webhook-quiet"))
                .andExpect(jsonPath("$.endpointHint").value("hooks.example.com"));

        select(admin, second);
        mvc.perform(get("/api/v1/alert-channels").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(0));
        mvc.perform(delete("/api/v1/alert-channels/" + channelId).session(admin).with(csrf()))
                .andExpect(status().isNotFound());

        select(admin, first);
        mvc.perform(delete("/api/v1/alert-channels/" + channelId).session(admin).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/alert-channels").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(0));
    }

    @Test
    void theEventListIsOwnTenantOnlyAndCanBeFilteredToItsRule() throws Exception {
        MockHttpSession admin = signedInOwner();
        TenantId first = enterNewTenant(admin, "event tenant one " + UUID.randomUUID());
        TenantId second = enterNewTenant(admin, "event tenant two " + UUID.randomUUID());
        select(admin, first);

        Instant now = Instant.now();
        UUID ruleId = UUID.randomUUID();
        states.append(new AlertEvent(
                UUID.randomUUID(),
                first,
                ruleId,
                "agent-1",
                AlertEventState.FIRING,
                "12",
                "10",
                false,
                now,
                "evaluator-a"));
        states.append(new AlertEvent(
                UUID.randomUUID(),
                second,
                UUID.randomUUID(),
                "agent-2",
                AlertEventState.RESOLVED,
                "3",
                "10",
                false,
                now,
                "evaluator-b"));

        mvc.perform(get("/api/v1/alert-events").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(1))
                .andExpect(jsonPath("$.records[0].targetKey").value("agent-1"))
                .andExpect(jsonPath("$.records[0].state").value("FIRING"));
        mvc.perform(get("/api/v1/alert-events?ruleId=" + ruleId).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(1));

        select(admin, second);
        mvc.perform(get("/api/v1/alert-events").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(1))
                .andExpect(jsonPath("$.records[0].targetKey").value("agent-2"));
    }

    @Test
    void anObserverReadsButCannotWriteChannelsOrEvents() throws Exception {
        MockHttpSession admin = signedInOwner();
        TenantId tenant = enterNewTenant(admin, "channel tenant " + UUID.randomUUID());
        select(admin, tenant);

        MockHttpSession viewer = signedInObserver(tenant);
        mvc.perform(get("/api/v1/alert-channels").session(viewer)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/alert-events").session(viewer)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/alert-channels")
                        .session(viewer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(channelJson("observer-forbidden", "https://hooks.example.com/x", "sign-me-secret")))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/alert-channels/" + UUID.randomUUID())
                        .session(viewer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(channelJson("observer-forbidden", "https://hooks.example.com/x", "sign-me-secret")))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/alert-channels/" + UUID.randomUUID())
                        .session(viewer)
                        .with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    void anAnonymousCallIsRefused() throws Exception {
        mvc.perform(get("/api/v1/alert-channels")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/alert-events")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/alert-channels")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(channelJson("anonymous", "https://hooks.example.com/x", "sign-me-secret")))
                .andExpect(status().isUnauthorized());
    }

    private static String channelJson(String name, String url, String signingSecret) {
        String webhook = "{\"url\":\"" + url + "\"";
        if (signingSecret != null) {
            webhook += ",\"signingSecret\":\"" + signingSecret + "\"";
        }
        webhook += "}";
        return "{\"name\":\"" + name + "\",\"kind\":\"WEBHOOK\",\"webhook\":" + webhook + "}";
    }

    private void select(MockHttpSession session, TenantId tenant) {
        ObservabilityBoundaryAuth.select(session, tenant);
    }

    private TenantId enterNewTenant(MockHttpSession admin, String displayName) {
        TenantId id = new TenantId(UUID.randomUUID());
        tenants.create(id, displayName, Instant.now());
        return id;
    }

    /** An OWNER of the standalone tenant; choosing a created tenant is {@link #select}. */
    private MockHttpSession signedInOwner() {
        return ObservabilityBoundaryAuth.session(ADMIN_ID, TenantId.STANDALONE, Role.OWNER);
    }

    private MockHttpSession signedInObserver(TenantId tenant) {
        return ObservabilityBoundaryAuth.session(VIEWER_ID, tenant, Role.OBSERVER);
    }

    static {
        try {
            Files.deleteIfExists(Path.of("target/alert-channels-api-test.db"));
        } catch (IOException cleaned) {
            throw new ExceptionInInitializerError(cleaned);
        }
    }
}
