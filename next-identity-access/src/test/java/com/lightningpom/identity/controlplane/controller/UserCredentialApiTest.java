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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Account-door assertions split from the original suite; every case and its order are unchanged.
 */
class UserCredentialApiTest extends UserApiSupport {
    private static final String DATABASE = "target/userCredentialApiTest-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        UserApiSupport.datasource(registry, DATABASE);
    }

    /**
     * The hole opened and closed: an administrator setting somebody's first password is only
     * survivable if that person can replace it. The assertions run in the order an operator would do them,
     * and the last one is the boundary stated as behaviour rather than as prose — a change here does not
     * sign anybody out.
     */
    @Test
    void aPersonCanReplaceTheSecretTheirAdministratorChose() throws Exception {
        String login = "rotate." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());

        MockHttpSession person = signInExpecting(login, NEW_SECRET, true);
        String rotatedSecret = "a-rotation-secret-2";

        mvc.perform(post("/api/v1/session/password")
                        .session(person)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"not-the-password\",\"newPassword\":\"" + rotatedSecret + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/session/password")
                        .session(person)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + NEW_SECRET + "\",\"newPassword\":\"short\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/session/password")
                        .session(person)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + NEW_SECRET + "\",\"newPassword\":\"" + rotatedSecret + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/session/password")
                        .session(person)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPassword\":\"" + rotatedSecret + "\"}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/v1/session/password")
                        .session(person)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + NEW_SECRET + "\",\"newPassword\":\"" + rotatedSecret + "\"}"))
                .andExpect(status().isNoContent());

        MockHttpSession staleAttempt = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(staleAttempt)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET + "\"}"))
                .andExpect(status().isUnauthorized());
        signIn(login, rotatedSecret);

        mvc.perform(get("/api/v1/tenants").session(person)).andExpect(status().isOk());

        String chain = chain();
        assertTrue(chain.contains("identity.password.change"), "the rotation is on the chain: " + chain);
        assertFalse(
                chain.contains(rotatedSecret) || chain.contains(NEW_SECRET),
                "and carries neither the old secret nor the new one: " + chain);
    }

    @Test
    void anAnonymousCallerCannotRotateAnything() throws Exception {
        mvc.perform(post("/api/v1/session/password")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + NEW_SECRET + "\",\"newPassword\":\"whatever-12345\"}"))
                .andExpect(status().isUnauthorized());
    }

    /**
     * The whole point of the requirement: an account whose password came from an administrator can sign in, and
     * can then do nothing except replace it. The last two assertions are the other half — the operator who
     * chose their own secret at boot is not put through this, and the lift happens on the live account rather
     * than on the next login.
     */
    @Test
    void anAccountBuiltFromAnAdminsPasswordCanDoNothingUntilItChangesThatPassword() throws Exception {
        String login = "gated." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());

        MockHttpSession person = signInExpecting(login, NEW_SECRET, true);
        mvc.perform(get("/api/v1/session").session(person))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordChangeRequired").value(true));

        mvc.perform(get("/api/v1/tenants").session(person)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/agents").session(person)).andExpect(status().isForbidden());

        String rotated = "chosen-by-the-person-1";
        mvc.perform(post("/api/v1/session/password")
                        .session(person)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + NEW_SECRET + "\",\"newPassword\":\"" + rotated + "\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/session").session(person))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordChangeRequired").value(false));
        mvc.perform(get("/api/v1/tenants").session(person)).andExpect(status().isOk());

        // The bootstrap operator typed their own secret into an environment variable; putting them through a
        // forced rotation would be friction with no adversary behind it.
        mvc.perform(get("/api/v1/session").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordChangeRequired").value(false));
    }

    @Test
    void theIdTheMemberListShowsIsTheIdRevokeAsksFor() throws Exception {
        String login = "revoked." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\",\"OBSERVER\"]}"))
                .andExpect(status().isCreated());

        MvcResult listed = mvc.perform(get("/api/v1/tenants/members").session(admin))
                .andExpect(status().isOk())
                .andReturn();
        String roster = listed.getResponse().getContentAsString();
        assertFalse(
                roster.contains(NEW_SECRET),
                "a roster gets read on a screen and pasted into tickets; it must not carry secrets: " + roster);

        String personId = null;
        for (Object row : (List<?>) JsonPath.read(roster, "$.records")) {
            // Bound to Object before stringifying: JsonPath.read is generic, and passed straight into
            // String.valueOf it infers char[] and throws a ClassCastException on a String value.
            Object name = JsonPath.read(row, "$.loginName");
            if (login.equals(String.valueOf(name))) {
                Object id = JsonPath.read(row, "$.id");
                personId = String.valueOf(id);
            }
        }
        assertNotNull(
                personId,
                "the person just created has to be findable in the list, otherwise the list " + "answers nothing: "
                        + roster);

        mvc.perform(post("/api/v1/tenants/members/revoke")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/tenants/members").session(admin))
                .andExpect(jsonPath("$.records[?(@.id == '" + personId + "')].roles[0]")
                        .value("OPERATOR"));
    }

    /**
     * The roster is the only place an owner can learn that somebody in their tenant still signs in with a
     * password they did not choose: {@code /session} reports the flag for the caller's own account, and an owner
     * cannot open anybody else's session. Both sides are pinned in one read — a person who owes a rotation and
     * the bootstrap operator who chose their own secret — because a flag stamped onto the whole roster would
     * pass a test that only looked for {@code true}.
     */
    @Test
    void theRosterShowsWhoIsStillOnSomebodyElsesPassword() throws Exception {
        String login = "roster." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());

        String roster = roster();
        assertTrue(
                passwordChangeRequiredOf(roster, login),
                "a person created here is on a password the administrator chose: " + roster);
        assertFalse(
                passwordChangeRequiredOf(roster, ADMIN),
                "and the operator who typed their own secret at boot is not swept up by it: " + roster);

        signInAndRotate(login, NEW_SECRET, "roster-chosen-1");

        assertFalse(
                passwordChangeRequiredOf(roster(), login),
                "the rotation lifts the flag in the owner's view too, not only in the person's own session");
    }

    @Test
    void anOperatorCannotReadWhoElseIsInTheTenant() throws Exception {
        String login = "peeker." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());

        MockHttpSession operator = signInAndRotate(login, NEW_SECRET, "peeker-chosen-1");
        mvc.perform(get("/api/v1/tenants/members").session(operator)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/tenants/members")).andExpect(status().isUnauthorized());
    }

    /**
     * The rescue route, walked end to end in the order a locked-out person and their administrator would meet
     * it: created, rotated, forgot, reset, and <em>back behind the gate</em>. That last step is the slice. A
     * reset that produced a settled credential would give the account a password the administrator knows and
     * tell it nothing further was needed, which the route meant to save people from undoes
     * it — so the assertions here are the ones that would go red first if the write used the wrong statement.
     */
    @Test
    void aResetPutsThePersonBackBehindTheGateTheyCameFrom() throws Exception {
        String login = "locked." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());

        signInAndRotate(login, NEW_SECRET, "they-chose-this-one");
        String personId = rosterIdOf(login);
        String rescue = "the-admins-new-one";

        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"" + rescue + "\"}"))
                .andExpect(status().isNoContent());

        // The secret they had chosen is dead, and the one the administrator typed gets them in — as a gated
        // session, which is the whole point.
        mvc.perform(post("/api/v1/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"they-chose-this-one\"}"))
                .andExpect(status().isUnauthorized());
        MockHttpSession rescued = signInExpecting(login, rescue, true);
        mvc.perform(get("/api/v1/agents").session(rescued)).andExpect(status().isForbidden());

        assertTrue(
                passwordChangeRequiredOf(roster(), login),
                "the roster shows the debt again, so the owner can see they created it");
        mvc.perform(get("/api/v1/session").session(rescued))
                .andExpect(jsonPath("$.passwordChangeRequired").value(true));

        mvc.perform(post("/api/v1/session/password")
                        .session(rescued)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + rescue + "\",\"newPassword\":\"they-chose-again-1\"}"))
                .andExpect(status().isNoContent());
        assertFalse(
                passwordChangeRequiredOf(roster(), login),
                "until they replace it, and then the owner's view stops saying so");
        mvc.perform(get("/api/v1/tenants").session(rescued)).andExpect(status().isOk());
    }

    @Test
    void aResetRecordsWhoDidItWithoutRecordingTheSecret() throws Exception {
        String login = "recorded." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        String personId = rosterIdOf(login);
        String rescue = "a-rescued-secret-1";

        MvcResult answered = mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"" + rescue + "\"}"))
                .andExpect(status().isNoContent())
                .andReturn();
        assertEquals(
                "",
                answered.getResponse().getContentAsString(),
                "204 with nothing back: echoing a fresh password would put it in a browser history");

        String chain = chain();
        assertTrue(
                chain.contains("identity.password.reset") && chain.contains("user/" + personId),
                "the chain has to say whose credential moved, and separately from a self-change: " + chain);
        assertFalse(chain.contains(rescue) || chain.contains(NEW_SECRET), "and never either password: " + chain);
    }

    @Test
    void anOperatorMayNotHandOutPasswords() throws Exception {
        String peer = "reset.peer." + UUID.randomUUID().toString().substring(0, 6);
        String login = "reset.op." + UUID.randomUUID().toString().substring(0, 6);
        for (String created : List.of(peer, login)) {
            mvc.perform(post("/api/v1/users")
                            .session(admin)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"loginName\":\"" + created + "\",\"password\":\"" + NEW_SECRET
                                    + "\",\"roles\":[\"OPERATOR\"]}"))
                    .andExpect(status().isCreated());
        }

        // Rotated first, or the 403 below would be the rotation guard and this would pass for the wrong reason.
        MockHttpSession operator = signInAndRotate(login, NEW_SECRET, "operator-may-not-1");
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + rosterIdOf(peer) + "\",\"password\":\"a-handout-secret\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error", containsString("RESET_MEMBER_PASSWORD")));

        assertTrue(
                passwordChangeRequiredOf(roster(), peer),
                "and the peer is still on the password the administrator chose, because nothing was written");
    }

    /**
     * The decision already taken, applied to the new door: an account whose own password is still
     * somebody else's may not hand out passwords. Adding this route to the guard's allow-list would have been
     * the tempting fix for "how does a new owner reset a colleague", and it would let an unrotated account
     * widen the exact state the gate exists to close.
     */
    @Test
    void anAccountThatOwesARotationMayNotResetAnybody() throws Exception {
        String boss = "unrotated.boss." + UUID.randomUUID().toString().substring(0, 6);
        String helper = "unrotated.helper." + UUID.randomUUID().toString().substring(0, 6);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + boss + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + helper + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated());

        MockHttpSession bossSession = signInExpecting(boss, NEW_SECRET, true);
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(bossSession)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + rosterIdOf(helper) + "\",\"password\":\"a-handout-secret\"}"))
                .andExpect(status().isForbidden());

        // The rotation ends every other session of the account, so the session that made the
        // change is the one that keeps working - the one that proved the current password.
        MockHttpSession rotated = signInAndRotate(boss, NEW_SECRET, "boss-chose-this-1");
        // Same caller, same request, one rotation later: the refusal above was the gate, and it is the only
        // thing that was standing in the way.
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(rotated)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + rosterIdOf(helper) + "\",\"password\":\"a-handout-secret\"}"))
                .andExpect(status().isNoContent());
    }

    @Test
    void theAdminDoorRefusesToChangeItsOwnCallersPassword() throws Exception {
        String personId = rosterIdOf(ADMIN);
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"self-inflicted-1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("/api/v1/session/password")));

        // The refusal is not cosmetic: the self-reset would have locked the only administrator out from behind
        // a gate it could not open again.
        signIn(ADMIN, ADMIN_SECRET);
    }

    /**
     * An id that is not in this tenant is refused with a sentence about tenants rather than one about existence
     * — the roster only ever shows the caller's own tenant, so this route must not become the place where
     * somebody learns who else is on the box. The two questions getting one answer is pinned against the store
     * in {@code ResetMemberPasswordUseCaseTest}; here it is pinned as the text an operator actually reads.
     */
    @Test
    void anIdOutsideThisTenantIsRefusedWithoutSayingWhetherItExists() throws Exception {
        int recorded = occurrences(chain(), "identity.password.reset");
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + UUID.randomUUID() + "\",\"password\":\"a-rescued-secret-1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("holds a role in the tenant you are standing in")));

        // Counted, not searched for: every test in this class shares one chain, so "absent" is not a claim
        // this file can make — only "this refusal added nothing" is.
        assertEquals(recorded, occurrences(chain(), "identity.password.reset"), "a refused reset records nothing");
    }

    @Test
    void aWeakOrUnprotectedResetRequestChangesNobody() throws Exception {
        String login = "weak.target." + UUID.randomUUID().toString().substring(0, 6);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        String personId = rosterIdOf(login);

        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"short\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("12")));
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"long-enough-secret\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"long-enough-secret\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/users/password/reset")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"long-enough-secret\"}"))
                .andExpect(status().isUnauthorized());

        // Every request above was refused, so the secret the person was created with still works.
        signInExpecting(login, NEW_SECRET, true);
    }
}
