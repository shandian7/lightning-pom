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

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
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
 * The invitation surface end to end: an OWNER mints, the secret appears once, an anonymous browser exchanges it
 * for a session, and the same secret cannot be used again.
 *
 * <p>The assertion that carries the slice is the round trip: the account created by the accepting request can
 * fetch {@code /api/v1/session} with the session it just received. That is what proves the invitation went
 * through the same session establisher as a password login rather than growing a second definition of "signed
 * in".
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret"
        })
class InvitationApiTest {

    private static final String DATABASE = "target/invitation-api-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static final String ADMIN = "sre_admin";
    private static final java.util.UUID ADMIN_ID = java.util.UUID.randomUUID();
    private static final java.util.UUID VIEWER_ID = java.util.UUID.randomUUID();
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final String INVITED_SECRET = "an-invited-secret-1";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private TenantStore tenants;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @Test
    void oneInvitationBecomesOneAccountAndOneSessionAndIsThenSpent() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String login = "invited." + UUID.randomUUID().toString().substring(0, 8);

        MvcResult created = mvc.perform(post("/api/v1/invitations")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"displayName\":\"Invited Person\","
                                + "\"roles\":[\"OPERATOR\"],\"ttlHours\":72}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").isNotEmpty())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andReturn();
        String code = JsonPath.read(created.getResponse().getContentAsString(), "$.code");
        String invitationId = JsonPath.read(created.getResponse().getContentAsString(), "$.id");

        mvc.perform(get("/api/v1/invitations").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].loginName").value(login))
                .andExpect(content().string(not(containsString(code))))
                .andExpect(content().string(not(containsString("digest"))));

        MockHttpSession invited = new MockHttpSession();
        MvcResult accepted = mvc.perform(post("/api/v1/invitations/accept")
                        .session(invited)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\",\"password\":\"" + INVITED_SECRET + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.roles[0]").value("OPERATOR"))
                .andExpect(jsonPath("$.passwordChangeRequired").value(false))
                .andReturn();

        mvc.perform(get("/api/v1/session")
                        .session((MockHttpSession) accepted.getRequest().getSession(false)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").isNotEmpty());

        UserAccount account = users.findByLogin(login).orElseThrow();
        assertThatInvitedAccountIsLocal(account);
        assertThatStoredPasswordMatches(account);

        mvc.perform(post("/api/v1/invitations/accept")
                        .session(new MockHttpSession())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\",\"password\":\"" + INVITED_SECRET + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVITATION_INVALID"));

        mvc.perform(delete("/api/v1/invitations/" + invitationId).session(owner).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("accepted")));
    }

    @Test
    void anInvitationFromATenantSuspendedAfterItWasSentCreatesNoAccount() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        MvcResult founded = mvc.perform(post("/api/v1/tenants")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Invitation tenant\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String tenantId = JsonPath.read(founded.getResponse().getContentAsString(), "$.tenant");
        mvc.perform(post("/api/v1/tenants/select")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenantId + "\"}"))
                .andExpect(status().isOk());
        String login = "suspended-invite." + UUID.randomUUID().toString().substring(0, 8);
        MvcResult created = mvc.perform(post("/api/v1/invitations")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated())
                .andReturn();
        String code = JsonPath.read(created.getResponse().getContentAsString(), "$.code");
        tenants.setStatus(TenantId.parse(tenantId), TenantStatus.SUSPENDED);

        mvc.perform(post("/api/v1/invitations/accept")
                        .session(new MockHttpSession())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\",\"password\":\"" + INVITED_SECRET + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVITATION_INVALID"));
        assertThat(users.findByLogin(login)).isEmpty();
    }

    @Test
    void anOperatorCannotMintOrListInvitations() throws Exception {
        String operator = "operator." + UUID.randomUUID().toString().substring(0, 8);
        users.save(
                UserAccount.local(
                        UUID.randomUUID(),
                        operator,
                        operator,
                        hasher.hash(INVITED_SECRET.toCharArray()),
                        Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OPERATOR),
                Instant.now());
        MockHttpSession session = signIn(operator, INVITED_SECRET);

        mvc.perform(get("/api/v1/invitations").session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(post("/api/v1/invitations")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"someone.new\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void aNameThatAlreadyHasAnAccountIsAConflictWithTheAlternative() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(post("/api/v1/invitations")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + ADMIN + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAME_TAKEN"))
                .andExpect(jsonPath("$.error").value(containsString("membership grant")));
    }

    @Test
    void aRevokedInvitationCanNoLongerBeAccepted() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String login = "revoked." + UUID.randomUUID().toString().substring(0, 8);

        MvcResult created = mvc.perform(post("/api/v1/invitations")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated())
                .andReturn();
        String code = JsonPath.read(created.getResponse().getContentAsString(), "$.code");
        String id = JsonPath.read(created.getResponse().getContentAsString(), "$.id");

        mvc.perform(delete("/api/v1/invitations/" + id).session(owner).with(csrf()))
                .andExpect(status().isNoContent());

        mvc.perform(post("/api/v1/invitations/accept")
                        .session(new MockHttpSession())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\",\"password\":\"" + INVITED_SECRET + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVITATION_INVALID"));
    }

    @Test
    void aWeakPasswordIsTheOneRefusalThatSaysWhatToFix() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String login = "weak." + UUID.randomUUID().toString().substring(0, 8);
        MvcResult created = mvc.perform(post("/api/v1/invitations")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated())
                .andReturn();
        String code = JsonPath.read(created.getResponse().getContentAsString(), "$.code");

        mvc.perform(post("/api/v1/invitations/accept")
                        .session(new MockHttpSession())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\",\"password\":\"short\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.error").value(containsString("12")));
    }

    private void assertThatInvitedAccountIsLocal(UserAccount account) {
        if (account.origin() != UserAccount.Origin.LOCAL || !account.isActive()) {
            throw new AssertionError("the invited account has to be a live local account: " + account);
        }
    }

    private void assertThatStoredPasswordMatches(UserAccount account) {
        if (!hasher.matches(INVITED_SECRET.toCharArray(), account.passwordHash())) {
            throw new AssertionError("the password chosen at acceptance is the one the account can sign in with");
        }
    }

    private MockHttpSession signIn(String loginName, String password) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + loginName + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk());
        return session;
    }
}
