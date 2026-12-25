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

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Account-door assertions split from the original suite; every case and its order are unchanged.
 */
class UserApiTest extends UserApiSupport {
    private static final String DATABASE = "target/userApiTest-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        UserApiSupport.datasource(registry, DATABASE);
    }

    @Test
    void aPersonCreatedHereRotatesItsPasswordAndThenSignsInHere() throws Exception {
        String login = "ops." + UUID.randomUUID().toString().substring(0, 8);

        MvcResult created = mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.loginName").value(login))
                .andExpect(jsonPath("$.roles").value(Matchers.contains("OPERATOR")))
                .andReturn();

        String body = created.getResponse().getContentAsString();
        assertFalse(
                body.contains(NEW_SECRET),
                "a creation response that echoes the secret turns every log into a credential store: " + body);
        assertFalse(
                body.contains("password"), "the field itself has no reason to be present, not even as null: " + body);

        MockHttpSession person = signInAndRotate(login, NEW_SECRET, "chosen-by-them-1");
        mvc.perform(get("/api/v1/tenants").session(person))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].tenant").value(Matchers.notNullValue()))
                .andExpect(jsonPath("$.records[0].roles").value(Matchers.contains("OPERATOR")));
    }

    @Test
    void theCreationIsOnTheChainWithoutTheSecret() throws Exception {
        String login = "audit." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"displayName\":\"Audited Person\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isCreated());

        String chain = chain();
        assertTrue(
                chain.contains("identity.user.create")
                        && chain.contains("user/" + login)
                        && chain.contains("role=OWNER"),
                "the chain has to say who was created and with what role: " + chain);
        assertFalse(chain.contains(NEW_SECRET), "and never the initial password: " + chain);
    }

    @Test
    void anAnonymousCallerCannotOpenTheDoor() throws Exception {
        mvc.perform(post("/api/v1/users")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"stranger\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aPostWithoutCsrfCreatesNobody() throws Exception {

        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"no.csrf\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isForbidden());
        assertFalse(exists("no.csrf"), "the token is checked before anything is written");
    }

    @Test
    void anOperatorMayNotMintCredentials() throws Exception {
        String login = "operator." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());

        // Rotated first: without that, the 403 below would be the rotation guard refusing, not the
        // authorization layer, and this test would pass while proving nothing.
        MockHttpSession operator = signInAndRotate(login, NEW_SECRET, "operator-chosen-1");
        mvc.perform(post("/api/v1/users")
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"one.more\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void aRefusedRequestLeavesNoAccountBehind() throws Exception {

        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"weak.person\",\"password\":\"short\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("12")));
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"-bad.name\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"no.roles\",\"password\":\"" + NEW_SECRET + "\",\"roles\":[]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"not.a.role\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"SUPERUSER\"]}"))
                .andExpect(status().isBadRequest());

        for (String refused : List.of("weak.person", "no.roles", "not.a.role")) {
            assertFalse(exists(refused), "a request this surface refused must not leave a row: " + refused);
        }
    }

    @Test
    void aTakenLoginNameIsAConflictAndBurnsNoSecondChainRecord() throws Exception {
        String login = "once.only." + UUID.randomUUID().toString().substring(0, 6);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isCreated());

        MvcResult second = mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error", containsString(login)))
                .andReturn();

        String chain = chain();
        assertEquals(
                1,
                occurrences(chain, "user/" + login),
                "and no second chain record either: " + second.getResponse().getContentAsString());
    }

    @Test
    void theCreatedPersonSeesExactlyTheTenantTheyWereMadeIn() throws Exception {
        String login = "peer." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated());

        MockHttpSession person = signInAndRotate(login, NEW_SECRET, "peer-chosen-1");
        // One membership in, one row out: the tenant list is keyed by the caller, not by the deployment, and
        // the tenant they were made in is the one their new session is standing in.
        mvc.perform(get("/api/v1/tenants").session(person))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records", Matchers.hasSize(1)))
                .andExpect(jsonPath("$.records[0].tenant").value(TenantId.STANDALONE.toString()))
                .andExpect(jsonPath("$.records[0].roles[0]").value("OBSERVER"))
                .andExpect(jsonPath("$.records[0].current").value(true));

        // The provisioner's own list is the counter-proof: the new account is not a tenant, and the new
        // person's existence does not widen anybody else's view.
        mvc.perform(get("/api/v1/tenants").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.tenant == '" + TenantId.STANDALONE + "')].roles[0]")
                        .value("OWNER"));
    }
}
