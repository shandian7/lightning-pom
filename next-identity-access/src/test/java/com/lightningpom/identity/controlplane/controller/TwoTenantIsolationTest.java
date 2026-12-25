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
package com.lightningpom.identity.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Two populated tenants, one request at a time.
 *
 * <p>The single-tenant fuzz could only prove that a forged scope did not widen anything - it had nothing to
 * widen into. Here the second tenant exists and has its own member, while the same administrator owns both
 * sides, which is where a leak hides best: one person, two memberships, one roster per request.
 *
 * <p>After sign-in the tenant comes from the session and never from the request. Two doors move it: the login,
 * which names one or lands in the founding tenant when it names none, and {@code POST /api/v1/tenants/select}.
 * So each case proves placement the only way the API allows - by what a roster contains, and more importantly by
 * what it does not.
 */
class TwoTenantIsolationTest extends UserApiSupport {

    private static final String DATABASE =
            "target/two-tenant-isolation-" + UUID.randomUUID() + "-" + System.nanoTime() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        datasource(registry, DATABASE);
    }

    @Test
    void eachTenantSeesOnlyItsOwnPeople() throws Exception {
        provision(admin, "a-probe", null);

        String second = createTenant("Isolation Two");
        String founding = String.valueOf(TenantId.STANDALONE.value());
        assertFalse(second.equals(founding), "the created tenant has to be a tenant of its own");

        // A second session, because selecting a tenant moves the session it was called on: the founding roster
        // has to stay readable from a session that still stands there.
        MockHttpSession inSecond = signIn(ADMIN, ADMIN_SECRET);
        standIn(inSecond, second);
        provision(inSecond, "b-user", second);

        Set<String> firstRoster = loginNames(members(admin));
        Set<String> secondRoster = loginNames(members(inSecond));

        assertTrue(firstRoster.contains(ADMIN), "the founder stays in the first roster");
        assertTrue(firstRoster.contains("a-probe"), "a freshly minted account is visible in its own tenant");
        assertFalse(firstRoster.contains("b-user"), "the second tenant's member leaked into the first roster");

        assertTrue(secondRoster.contains("b-user"), "the account minted inside the second tenant is in its roster");
        // The creator holds OWNER in the tenant they created, so the same person legitimately appears on both
        // sides; the claim is about which *other* people crossed, not about the one who owns both rosters.
        assertTrue(secondRoster.contains(ADMIN), "the founder is a member of the tenant they created");
        assertFalse(secondRoster.contains("a-probe"), "the first tenant's member leaked across");
    }

    /**
     * A fresh sign-in carries no tenant, so it lands in the founding tenant instead of inheriting whatever the
     * last session had selected. Without that, "which tenant am I in" would depend on which tab was used last.
     */
    @Test
    void signingAgainLandsInTheFoundingTenantRatherThanTheLastSelection() throws Exception {
        String second = createTenant("Isolation Round Trip");

        MockHttpSession inSecond = signIn(ADMIN, ADMIN_SECRET);
        standIn(inSecond, second);
        provision(inSecond, "c-probe", second);
        assertTrue(loginNames(members(inSecond)).contains("c-probe"), "the marker is in the selected tenant");

        MockHttpSession back = signIn(ADMIN, ADMIN_SECRET);

        Set<String> backRoster = loginNames(members(back));
        assertFalse(
                backRoster.contains("c-probe"),
                "a fresh sign-in stayed in the tenant the previous session had selected");
        assertTrue(backRoster.contains(ADMIN), "the founder's own roster is what a fresh sign-in reads");
    }

    /** Creates a tenant from the provisioner's session and answers its id. */
    private String createTenant(String displayName) throws Exception {
        String body = mvc.perform(post("/api/v1/tenants")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"" + displayName + "\"}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return tenantOf(body);
    }

    /** Moves the session into a tenant it holds a membership in. This is the only request allowed to name one. */
    private void standIn(MockHttpSession session, String tenant) throws Exception {
        mvc.perform(post("/api/v1/tenants/select")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenant + "\"}"))
                .andExpect(status().isOk());
    }

    /**
     * Mint an account in the session's own tenant, then return its signed-in handle.
     *
     * <p>The tenant is passed to the sign-in because it has to be: a login that names none lands in the founding
     * tenant, and a person whose only membership is another tenant is refused there. That is the same rule the
     * isolation claim rests on, met from the other side.
     */
    private MockHttpSession provision(MockHttpSession as, String loginName, String tenant) throws Exception {
        String issued = "issued-" + loginName + "-secret";
        String chosen = "chosen-" + loginName + "-secret";
        mvc.perform(post("/api/v1/users")
                        .session(as)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\""
                                + loginName
                                + "\",\"displayName\":\"probe\",\"password\":\""
                                + issued
                                + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(result -> assertEquals(
                        201,
                        result.getResponse().getStatus(),
                        () -> "minting " + loginName + " answered "
                                + result.getResponse().getStatus()));
        MockHttpSession probe = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(probe)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(loginName, issued, tenant)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordChangeRequired").value(true));
        mvc.perform(post("/api/v1/session/password")
                        .session(probe)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + issued + "\",\"newPassword\":\"" + chosen + "\"}"))
                .andExpect(status().isNoContent());
        return probe;
    }

    private static String loginBody(String loginName, String password, String tenant) {
        String base = "{\"loginName\":\"" + loginName + "\",\"password\":\"" + password + "\"";
        return tenant == null ? base + "}" : base + ",\"tenant\":\"" + tenant + "\"}";
    }

    private String members(MockHttpSession session) throws Exception {
        return mvc.perform(get("/api/v1/tenants/members?current=1&size=200").session(session))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
    }

    private static Set<String> loginNames(String page) {
        Set<String> names = new TreeSet<>();
        for (Object row : (List<?>) JsonPath.read(page, "$.records")) {
            // Bound to Object before stringifying, for the reason the base fixture writes down: JsonPath.read is
            // generic, and a call straight into String.valueOf infers char[] and throws on a String value.
            Object name = JsonPath.read(row, "$.loginName");
            names.add(String.valueOf(name));
        }
        return names;
    }

    /**
     * The tenant a response names, as the text it is.
     *
     * <p>A method rather than an inline call for a reason worth keeping: {@code String.valueOf(JsonPath.read(...))}
     * resolves the generic inference to {@code String.valueOf(char[])}, so the compiler inserts a cast to
     * {@code char[]} and the JSON string fails it at runtime. Naming the return type makes the inference choose
     * {@code String} instead.
     */
    private static String tenantOf(String page) {
        return JsonPath.read(page, "$.tenant");
    }
}
