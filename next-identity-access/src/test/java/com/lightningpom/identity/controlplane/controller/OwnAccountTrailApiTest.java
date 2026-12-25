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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lightningpom.identity.core.identity.BootstrapAdminAccount;
import com.lightningpom.identity.core.usecase.ChangePasswordUseCase;
import com.lightningpom.identity.core.usecase.CreateUserUseCase;
import com.lightningpom.identity.core.usecase.ResetMemberPasswordUseCase;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The account-scoped read, answered over HTTP by the account it belongs to.
 *
 * <p>An earlier measurement exposed the loop this closes: an administrator's reset is recorded with its actor and its
 * instant, while the reset account - refused every work route by the password-change guard - could not read that
 * chain, and could not read the roster that turns the actor into a name either. The console was moving the
 * operator because of one answer, and the explanation of that answer sat behind the same refusal. So these tests
 * assert both halves together: the tenant-wide trail still refuses, and this one read does not.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=provisioner",
            "lightningpom.security.bootstrap-admin-password=provisioner-secret-1"
        })
class OwnAccountTrailApiTest {

    private static final String DATABASE = "target/own-account-trail-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "provisioner";
    private static final String ADMIN_SECRET = "provisioner-secret-1";
    private static final String HANDOUT = "handed-over-by-admin-1";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    private final JsonMapper json = JsonMapper.builder().build();

    private MockHttpSession admin;

    @BeforeEach
    void signInTheProvisioner() throws Exception {
        admin = signIn(ADMIN, ADMIN_SECRET);
    }

    @Test
    void anAccountThatOwesAChangeReadsWhoMovedItAndWhen() throws Exception {
        String login = createPerson("owes");
        String moved = resetByAdmin(login);
        MockHttpSession person = signIn(login, moved);

        // The refusal stands where it belongs: the tenant's whole trail is not this account's to read yet.
        mvc.perform(get("/api/v1/audit/tail").session(person))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));

        MvcResult answered = mvc.perform(get("/api/v1/me/events").session(person))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.complete").value(true))
                .andReturn();

        JsonNode events =
                json.readTree(answered.getResponse().getContentAsString()).path("events");
        JsonNode reset = naming(events, ResetMemberPasswordUseCase.ACTION);
        assertEquals(
                userIdOf(ADMIN),
                reset.path("actor").asString(),
                "the answer to 'who did this' is the actor column, and nobody else's: " + reset);
        assertNotNull(
                reset.path("actorDisplayName").asString(null),
                "a name is given where the deployment still knows the account: " + events);
        assertTrue(
                reset.path("occurredAtEpochMillis").asLong() > 0,
                "the instant is the other half of the question: " + reset);
    }

    @Test
    void theAnswerNamesNoOtherAccount() throws Exception {
        String me = createPerson("reader");
        String colleague = createPerson("colleague");
        String colleagueId = userIdOf(colleague);
        String mine = resetByAdmin(me);
        resetByAdmin(colleague);

        MvcResult answered = mvc.perform(get("/api/v1/me/events").session(signIn(me, mine)))
                .andExpect(status().isOk())
                .andReturn();
        String body = answered.getResponse().getContentAsString();
        JsonNode events = json.readTree(body).path("events");

        assertTrue(
                body.contains(ResetMemberPasswordUseCase.ACTION),
                "the reset that put this account into its current state belongs in its own trail: " + body);
        // Counted rather than searched: the response does not echo a target column at all, so a widened scope
        // leaks a colleague's row without ever printing the colleague's id. The first pass over this slice
        // found exactly that hole, and an assertion on the number of rows is what closes it.
        assertEquals(
                1,
                countOf(events, ResetMemberPasswordUseCase.ACTION),
                "this account was handed over once, so its trail carries one such row - a second one belongs to"
                        + " somebody else (" + colleague + " = " + colleagueId + "): " + body);
        assertTrue(
                !body.contains(colleagueId),
                "one account's trail must not carry another account's id: the scope is structural here, not a"
                        + " filter a reader hopes was applied: " + body);
    }

    @Test
    void theReadersOwnChangeAppearsTooAndNewestFirst() throws Exception {
        String login = createPerson("rotator");
        String moved = resetByAdmin(login);
        MockHttpSession person = signIn(login, moved);

        mvc.perform(post("/api/v1/session/password")
                        .session(person)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + moved + "\",\"newPassword\":\"their-own-secret-1\"}"))
                .andExpect(status().isNoContent());

        JsonNode events = json.readTree(mvc.perform(get("/api/v1/me/events").session(person))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .path("events");

        assertEquals(
                ChangePasswordUseCase.ACTION,
                events.get(0).path("action").asString(),
                "the newest row is the operator's own replacement of the handout: " + events);
        assertEquals(
                userIdOf(login),
                events.get(0).path("actor").asString(),
                "their own change names them, not the provisioner: " + events.get(0));
        naming(events, ResetMemberPasswordUseCase.ACTION);
    }

    /**
     * The handout itself is on the chain, written with the login name in the target column - the
     * read matches both id spaces, so the person who owes a change can also read who handed them the first
     * password, which is the question the rotate card's explainer raises and could not answer.
     */
    @Test
    void theFirstPasswordNamesWhoHandedItOver() throws Exception {
        String login = createPerson("first-password");
        String moved = resetByAdmin(login);

        JsonNode events = json.readTree(mvc.perform(get("/api/v1/me/events").session(signIn(login, moved)))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .path("events");

        JsonNode created = naming(events, CreateUserUseCase.ACTION);
        assertEquals(
                userIdOf(ADMIN),
                created.path("actor").asString(),
                "the account that handed over the first password is the provisioner: " + created);
        assertNotNull(
                created.path("actorDisplayName").asString(null),
                "the provisioner is a known account, so its name comes back: " + created);
        assertEquals(
                1,
                countOf(events, CreateUserUseCase.ACTION),
                "creation rows are matched by exact login name, so nobody else's handover can ride in: " + events);
        assertEquals(
                0,
                countOf(events, BootstrapAdminAccount.ACTION),
                "this account was created, not bootstrapped - the deployment row names only its own account: "
                        + events);
    }

    /**
     * The deployment leg of the same answer: {@code identity.bootstrap} writes actor {@code system} - text that
     * is not an id - so the trail keeps the row and gives it no name, rather than inventing one.
     */
    @Test
    void theBootstrappedAccountReadsWhoBroughtItUp() throws Exception {
        MockHttpSession adminSession = signIn(ADMIN, ADMIN_SECRET);

        JsonNode events = json.readTree(mvc.perform(get("/api/v1/me/events").session(adminSession))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .path("events");

        JsonNode bootstrapped = naming(events, BootstrapAdminAccount.ACTION);
        assertEquals(
                "system",
                bootstrapped.path("actor").asString(),
                "the deployment itself brought this account up: " + bootstrapped);
        assertEquals(
                null,
                bootstrapped.path("actorDisplayName").asString(null),
                "\"system\" is not an account this roster can name, and no name may be invented: " + bootstrapped);
        assertEquals(
                1,
                countOf(events, BootstrapAdminAccount.ACTION),
                "the bootstrap row is written once, at first start: " + events);
    }

    @Test
    void anAnonymousReadGetsTheContractAnswer() throws Exception {
        mvc.perform(get("/api/v1/me/events"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("NOT_SIGNED_IN"));
    }

    @Test
    void theReadIsExemptButNotPublic() throws Exception {
        String login = createPerson("still-owing");
        String moved = resetByAdmin(login);
        MockHttpSession person = signIn(login, moved);

        // Exempt for a session that owes a change, so the guard cannot hide the reason it refuses - and still
        // a 401 for anybody without one, because "your own trail" has no referent until there is a you.
        mvc.perform(get("/api/v1/me/events").session(person))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events[0].action").exists());
        mvc.perform(get("/api/v1/audit/tail").session(person)).andExpect(status().isForbidden());
    }

    private String createPerson(String label) throws Exception {
        String login = label + "." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"displayName\":\"" + label + "\","
                                + "\"password\":\"" + HANDOUT + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        return login;
    }

    /**
     * The act the read exists to explain. Creating a person with a handout already puts them under the guard, but
     * it is not a reset - that was found while writing this, and the distinction is the reason the
     * helper is explicit rather than a reused creation.
     */
    private String resetByAdmin(String loginName) throws Exception {
        String replacement = "moved-by-admin-" + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + userIdOf(loginName) + "\",\"password\":\"" + replacement + "\"}"))
                .andExpect(status().isNoContent());
        return replacement;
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

    /** The roster is the platform's own answer for ids, so no test here re-implements a lookup. */
    private String userIdOf(String loginName) throws Exception {
        JsonNode roster =
                json.readTree(mvc.perform(get("/api/v1/tenants/members").session(admin))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
        for (JsonNode row : roster.path("records")) {
            if (loginName.equals(row.path("loginName").asString())) {
                return row.path("id").asString();
            }
        }
        throw new IllegalStateException("no roster row for " + loginName + ": " + roster);
    }

    private static int countOf(JsonNode events, String action) {
        int seen = 0;
        for (JsonNode event : events) {
            if (action.equals(event.path("action").asString())) {
                seen++;
            }
        }
        return seen;
    }

    private static JsonNode naming(JsonNode events, String action) {
        for (JsonNode event : events) {
            if (action.equals(event.path("action").asString())) {
                return event;
            }
        }
        throw new AssertionError("no " + action + " event in " + events);
    }
}
