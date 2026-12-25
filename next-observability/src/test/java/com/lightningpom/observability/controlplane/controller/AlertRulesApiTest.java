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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Role;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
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
 * The alert rule page's CRUD doors over HTTP, on the real SQLite adapter.
 *
 * <p>The summary test owns the aggregate and the two write doors (silence, resend); this one owns the rule
 * lifecycle itself: a rule created in one tenant is invisible in another, an update moves the row, a delete
 * takes it off the list, and the observer role reads but cannot write. The JSON shape is pinned at the
 * boundary because the console builds its form from these field names.
 */
@AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret"
        })
class AlertRulesApiTest {

    private static final String DATABASE = "target/alert-rules-api-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static final String ADMIN = "pipeline_admin";
    private static final java.util.UUID ADMIN_ID = java.util.UUID.randomUUID();
    private static final java.util.UUID VIEWER_ID = java.util.UUID.randomUUID();
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final String VIEWER = "alert_rules_viewer";
    private static final String VIEWER_SECRET = "a-viewer-secret-long-enough";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private TenantStore tenants;

    @Autowired
    private UserStore users;

    @Autowired
    private AlertChannelStore channels;

    @Test
    void aRuleTravelsCreateListUpdatePreviewDeleteAndStaysInsideItsTenant() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        TenantId first = enterNewTenant(admin, "rule tenant one " + UUID.randomUUID());
        TenantId second = enterNewTenant(admin, "rule tenant two " + UUID.randomUUID());

        Ownership ownership = seedOwnership(first);
        seedOwnership(second);
        select(admin, first);
        MvcResult created = mvc.perform(post("/api/v1/alert-rules")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ruleJson("stale-critical", "CRITICAL", true, ownership)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("stale-critical"))
                .andExpect(jsonPath("$.severity").value("CRITICAL"))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.type").value("AGENT_STALE"))
                .andReturn();
        Matcher id = Pattern.compile("\"id\":\"([0-9a-f-]{36})\"")
                .matcher(created.getResponse().getContentAsString());
        assertTrue(id.find(), "the created rule answer carries its id");
        String ruleId = id.group(1);

        mvc.perform(get("/api/v1/alert-rules").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(1));

        mvc.perform(put("/api/v1/alert-rules/" + ruleId)
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ruleJson("stale-quiet", "WARNING", false, ownership)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("stale-quiet"))
                .andExpect(jsonPath("$.enabled").value(false));

        mvc.perform(post("/api/v1/alert-rules/" + ruleId + "/preview")
                        .session(admin)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ruleId").value(ruleId))
                .andExpect(jsonPath("$.complete").value(true));

        select(admin, second);
        mvc.perform(get("/api/v1/alert-rules").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(0));
        mvc.perform(delete("/api/v1/alert-rules/" + ruleId).session(admin).with(csrf()))
                .andExpect(status().isNotFound());

        select(admin, first);
        mvc.perform(delete("/api/v1/alert-rules/" + ruleId).session(admin).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/alert-rules").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(0));
    }

    @Test
    void anObserverReadsTheRulesButCannotWriteThem() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        TenantId tenant = enterNewTenant(admin, "rule tenant " + UUID.randomUUID());
        Ownership ownership = seedOwnership(tenant);
        select(admin, tenant);
        MvcResult created = mvc.perform(post("/api/v1/alert-rules")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ruleJson("observer-target", "WARNING", true, ownership)))
                .andExpect(status().isCreated())
                .andReturn();
        Matcher id = Pattern.compile("\"id\":\"([0-9a-f-]{36})\"")
                .matcher(created.getResponse().getContentAsString());
        assertTrue(id.find(), "the created rule answer carries its id");
        String ruleId = id.group(1);

        MockHttpSession viewer = signInViewer(tenant);
        mvc.perform(get("/api/v1/alert-rules").session(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(1));
        mvc.perform(post("/api/v1/alert-rules")
                        .session(viewer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ruleJson("observer-forbidden", "WARNING", true, ownership)))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/alert-rules/" + ruleId)
                        .session(viewer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ruleJson("observer-forbidden", "WARNING", true, ownership)))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/alert-rules/" + ruleId).session(viewer).with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    void anAnonymousCallIsRefused() throws Exception {
        mvc.perform(get("/api/v1/alert-rules")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/alert-rules")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ruleJson(
                                "anonymous", "WARNING", true, new Ownership(UUID.randomUUID(), UUID.randomUUID()))))
                .andExpect(status().isUnauthorized());
    }

    private static String ruleJson(String name, String severity, boolean enabled, Ownership ownership) {
        return "{\"name\":\"" + name + "\",\"type\":\"AGENT_STALE\",\"severity\":\"" + severity + "\",\"enabled\":"
                + enabled
                + ",\"params\":{\"staleMinutes\":15},\"repeatMinutes\":60,\"resolveAfterClean\":2,"
                + "\"notifyOnResolve\":true,\"ownerUserIds\":[\"" + ownership.owner() + "\"],"
                + "\"channelIds\":[\"" + ownership.channel() + "\"]}";
    }

    /** A rule needs a member to own it and a live channel to notify through; both are seeded per tenant. */
    private Ownership seedOwnership(TenantId tenant) {
        Instant now = Instant.now();
        var owner = UserAccount.local(
                UUID.randomUUID(),
                "rule-owner-" + UUID.randomUUID().toString().substring(0, 8),
                "Rule Owner",
                "test:not-a-real-verifier",
                now);
        users.save(owner, tenant, Set.of(Role.OWNER), now);
        var channel = new AlertChannel(
                UUID.randomUUID(),
                tenant,
                "ops-webhook",
                AlertChannelKind.WEBHOOK,
                AlertChannelProvider.GENERIC,
                "https://hooks.example.com/alerts",
                new SealedSecret("v1:sealed", 1),
                true,
                "operator",
                now,
                "operator",
                now);
        channels.create(channel);
        return new Ownership(owner.id(), channel.id());
    }

    private record Ownership(UUID owner, UUID channel) {}

    private void select(MockHttpSession session, TenantId tenant) {
        ObservabilityBoundaryAuth.select(session, tenant);
    }

    private TenantId enterNewTenant(MockHttpSession admin, String displayName) {
        TenantId id = new TenantId(UUID.randomUUID());
        tenants.create(id, displayName, Instant.now());
        ObservabilityBoundaryAuth.select(admin, id);
        return id;
    }

    private MockHttpSession signInViewer(TenantId tenant) {
        return ObservabilityBoundaryAuth.session(VIEWER_ID, tenant, Role.OBSERVER);
    }

    private MockHttpSession signIn(String loginName, String password) {
        return ObservabilityBoundaryAuth.session(ADMIN_ID, TenantId.STANDALONE, Role.OWNER);
    }

    static {
        try {
            Files.deleteIfExists(Path.of("target/alert-rules-api-test.db"));
        } catch (IOException cleaned) {
            throw new ExceptionInInitializerError(cleaned);
        }
    }
}
