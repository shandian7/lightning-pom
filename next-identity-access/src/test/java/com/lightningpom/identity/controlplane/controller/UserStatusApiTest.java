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

import com.lightningpom.identity.core.usecase.SetAccountStatusUseCase;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Account-door assertions split from the original suite; every case and its order are unchanged.
 */
class UserStatusApiTest extends UserApiSupport {
    private static final String DATABASE = "target/userStatusApiTest-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        UserApiSupport.datasource(registry, DATABASE);
    }

    /**
     * The state guard and the login path have refused since the first commit, with no route that could
     * put it on an account. Walked in the order an operator would: suspend, find the person locked out, put
     * them back, find them working again — and in the middle, the two things that must hold: the roster says
     * which members are suspended (it already carried the status, and now something can set it), and the
     * person's password survives both writes untouched.
     */
    @Test
    void aSuspendedPersonIsLockedOutUntilAPeerPutsThemBack() throws Exception {
        String login = "suspended." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        String chosen = "they-chose-this-" + UUID.randomUUID().toString().substring(0, 4);
        MockHttpSession person = signInAndRotate(login, NEW_SECRET, chosen);
        String personId = rosterIdOf(login);

        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isNoContent());
        assertEquals(
                "DISABLED",
                statusInRoster(login),
                "the roster is where an owner sees who is stopped, and it carried this column before anything "
                        + "could set it");

        mvc.perform(post("/api/v1/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + chosen + "\"}"))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/v1/users/enable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isNoContent());
        assertEquals("ACTIVE", statusInRoster(login));
        signIn(login, chosen);

        String chain = chain();
        assertTrue(
                chain.contains(SetAccountStatusUseCase.DISABLE_ACTION)
                        && chain.contains(SetAccountStatusUseCase.ENABLE_ACTION),
                "both directions are their own record, so 'who did I suspend' is one search token: " + chain);
        assertFalse(chain.contains(chosen) || chain.contains(NEW_SECRET), "and neither carries a password: " + chain);
    }

    /**
     * The id the roster shows is text on the wire and has to be a UUID below it. A malformed one is refused in
     * the words every user id uses, before any store is asked: an id that cannot be read is not a tenant answer,
     * and it is a 400 rather than a 500.
     */
    @Test
    void aUserIdThatIsNotAUuidIsRefusedByTheAccountRoutes() throws Exception {
        for (String route : List.of("/api/v1/users/disable", "/api/v1/users/enable", "/api/v1/users/mfa/reset")) {
            mvc.perform(post(route)
                            .session(admin)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"userId\":\"not-a-uuid\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("a user id has to be a UUID"))
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
    }

    /**
     * Suspension ends the sessions the account already holds, and the next
     * request carrying one is refused. Before the registry existed this test asserted the opposite, because
     * there was nowhere to evict from.
     */
    @Test
    void suspendingSomebodyEndsTheSessionTheyHold() throws Exception {
        String login = "insession." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        MockHttpSession person = signInAndRotate(login, NEW_SECRET, "in-session-secret-1");
        String personId = rosterIdOf(login);

        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/tenants").session(person)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"in-session-secret-1\"}"))
                .andExpect(status().isUnauthorized());
    }

    /**
     * Two routes meeting on the same account, and the order that must not work: a suspended person handed a
     * fresh password by an administrator still cannot sign in. If a reset lifted the suspension — or if the
     * login path checked the credential and not the status — "the account is stopped" would mean nothing to
     * anybody with an owner's patience. A credential write touches the credential and nothing else; this is what that
     * decision is worth.
     */
    @Test
    void aHandedOutPasswordIsNoWayBackIntoASuspendedAccount() throws Exception {
        String login = "stopped.shut." + UUID.randomUUID().toString().substring(0, 6);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        signInAndRotate(login, NEW_SECRET, "their-own-one-1");
        String personId = rosterIdOf(login);

        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"a-handout-secret\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(post("/api/v1/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"a-handout-secret\"}"))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/v1/users/enable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isNoContent());
        // And when they do come back, they come back owing the rotation the handout created: two routes, and
        // neither one is a way around the other.
        MockHttpSession back = signInExpecting(login, "a-handout-secret", true);
        mvc.perform(get("/api/v1/tenants").session(back)).andExpect(status().isForbidden());
    }

    /**
     * The same invariant, reached by a different verb: the rows and the roles all stay when a person is
     * suspended, so the last owner who can still sign in is exactly as load-bearing as the only owner there is.
     * Walked as two suspensions rather than one, because one refusal could be an accident about a specific
     * person — what is being protected is the number of people left.
     */
    @Test
    void theSecondToLastOwnerCanBeStoppedButTheLastOneCannot() throws Exception {
        String second = "last.owner.b." + UUID.randomUUID().toString().substring(0, 6);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + second + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isCreated());
        MockHttpSession secondSession = signInAndRotate(second, NEW_SECRET, "second-owner-secret");
        String firstId = rosterIdOf(ADMIN);
        String secondId = rosterIdOf(second);

        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + firstId + "\"}"))
                .andExpect(status().isNoContent());

        // The suspension above ended the provisioner's own session, which is the new behaviour. The second
        // owner drives the rest of the walk so the test measures the count, not a session that is gone.
        mvc.perform(post("/api/v1/users/disable")
                        .session(secondSession)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + secondId + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("last active owner")));

        // The 400 rather than a 403 is the whole message: the caller has the permission, and the state that
        // would follow is what is refused. Putting the first one back proves it was the count, not the person.
        mvc.perform(post("/api/v1/users/enable")
                        .session(secondSession)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + firstId + "\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/v1/users/disable")
                        .session(secondSession)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + secondId + "\"}"))
                .andExpect(status().isNoContent());
    }

    @Test
    void aRefusedOrUnprotectedStatusRequestChangesNobody() throws Exception {
        String login = "status.noop." + UUID.randomUUID().toString().substring(0, 6);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        String personId = rosterIdOf(login);

        mvc.perform(post("/api/v1/users/enable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("already active")));
        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/users/disable")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("holds a role in the tenant you are standing in")));

        assertEquals("ACTIVE", statusInRoster(login), "every request above was refused");
        signInExpecting(login, NEW_SECRET, true);
    }

    @Test
    void anOperatorMayNeitherSuspendNorReinstate() throws Exception {
        String peer = "status.peer." + UUID.randomUUID().toString().substring(0, 6);
        String operator = "status.op." + UUID.randomUUID().toString().substring(0, 6);
        for (String created : List.of(peer, operator)) {
            mvc.perform(post("/api/v1/users")
                            .session(admin)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"loginName\":\"" + created + "\",\"password\":\"" + NEW_SECRET
                                    + "\",\"roles\":[\"OPERATOR\"]}"))
                    .andExpect(status().isCreated());
        }
        // Rotated first, or the 403 below would be the rotation guard rather than the authorization layer.
        MockHttpSession asOperator = signInAndRotate(operator, NEW_SECRET, "operator-status-secret");
        String peerId = rosterIdOf(peer);

        for (String verb : List.of("disable", "enable")) {
            mvc.perform(post("/api/v1/users/" + verb)
                            .session(asOperator)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"userId\":\"" + peerId + "\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error", containsString("MANAGE_USER_STATUS")));
        }
        assertEquals("ACTIVE", statusInRoster(peer));
    }
}
