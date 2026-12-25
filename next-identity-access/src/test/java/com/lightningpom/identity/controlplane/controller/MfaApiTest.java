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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.security.Base32;
import com.lightningpom.core.security.Totp;
import java.time.Instant;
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

/**
 * The second factor over HTTP, with enforcement switched on for this class only.
 *
 * <p>Most classes sign in as the bootstrap OWNER and call work routes under the default optional policy. Here the
 * stricter policy is explicitly switched on, and the bootstrap OWNER itself has to enroll before it can administer
 * anything - which is the upgrade path an enforced deployment takes, and therefore what the tests exercise.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret",
            "lightningpom.mfa.enforce-required-roles=true",
            "lightningpom.mfa.key=AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="
        })
class MfaApiTest {

    private static final String DATABASE = "target/mfa-api-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static final String ADMIN = "sre_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";

    private static MockHttpSession adminSession;
    private static String adminTotpSecret;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private AuditRecorder audit;

    @BeforeEach
    void ensureTheAdministratorCanAdminister() throws Exception {
        if (adminSession != null) {
            MvcResult check =
                    mvc.perform(get("/api/v1/session").session(adminSession)).andReturn();
            if (check.getResponse().getStatus() == 200) {
                return;
            }
        }
        if (adminTotpSecret == null) {
            MockHttpSession session = new MockHttpSession();
            login(session, ADMIN, ADMIN_SECRET, null);
            adminTotpSecret = enroll(session);
            activate(session, codeAt(adminTotpSecret, 0));
            adminSession = session;
            return;
        }
        MockHttpSession session = new MockHttpSession();
        login(session, ADMIN, ADMIN_SECRET, codeAt(adminTotpSecret, 1));
        adminSession = session;
    }

    @Test
    void aRequiredAccountIsConfinedToEnrollmentUntilItConfirmsACode() throws Exception {
        String login = "mfa-operator-" + UUID.randomUUID();
        createUser(login, "OPERATOR");

        MockHttpSession session = new MockHttpSession();
        MvcResult loginResult = login(session, login, "member-secret-long", null);
        assertThat(loginResult.getResponse().getContentAsString()).contains("\"mfaEnrollmentRequired\":true");
        rotate(session, "member-secret-long", "member-secret-two");

        mvc.perform(get("/api/v1/tenants").session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MFA_ENROLLMENT_REQUIRED"));

        String secret = enroll(session);
        activate(session, codeAt(secret, 0));

        mvc.perform(get("/api/v1/session").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaEnrolled").value(true))
                .andExpect(jsonPath("$.mfaEnrollmentRequired").value(false));
        mvc.perform(get("/api/v1/tenants").session(session)).andExpect(status().isOk());
    }

    @Test
    void anEnrolledAccountMustSubmitTheCodeAndTheSameStepCannotBeSpentTwice() throws Exception {
        String login = "mfa-replay-" + UUID.randomUUID();
        createUser(login, "OPERATOR");
        MockHttpSession enrolled = new MockHttpSession();
        login(enrolled, login, "member-secret-long", null);
        rotate(enrolled, "member-secret-long", "member-secret-two");
        String secret = enroll(enrolled);
        activate(enrolled, codeAt(secret, 0));

        MockHttpSession first = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(first)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"member-secret-two\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MFA_REQUIRED"));

        mvc.perform(post("/api/v1/login")
                        .session(first)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(login, "member-secret-two", "000000")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MFA_INVALID"));

        String code = codeAt(secret, 1);
        login(first, login, "member-secret-two", code);

        MockHttpSession second = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(second)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(login, "member-secret-two", code)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MFA_REPLAYED"));
    }

    @Test
    void anObserverMaySignInWithoutAFactorAndRemoveTheOptionalOneWithACode() throws Exception {
        String login = "mfa-observer-" + UUID.randomUUID();
        createUser(login, "OBSERVER");

        MockHttpSession session = new MockHttpSession();
        MvcResult result = login(session, login, "member-secret-long", null);
        assertThat(result.getResponse().getContentAsString()).contains("\"mfaEnrollmentRequired\":false");
        rotate(session, "member-secret-long", "member-secret-two");
        mvc.perform(get("/api/v1/session").session(session)).andExpect(status().isOk());

        String secret = enroll(session);
        activate(session, codeAt(secret, 0));
        mvc.perform(post("/api/v1/session/mfa/disable")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + codeAt(secret, 1) + "\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/session").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaEnrolled").value(false));
    }

    @Test
    void activationAttemptsAreThrottledBeforeTheCodeIsCompared() throws Exception {
        String login = "mfa-activate-throttle-" + UUID.randomUUID();
        createUser(login, "OBSERVER");
        MockHttpSession session = new MockHttpSession();
        login(session, login, "member-secret-long", null);
        rotate(session, "member-secret-long", "member-secret-two");
        enroll(session);

        for (int attempt = 0; attempt < LoginThrottle.MAX_FAILURES; attempt++) {
            mvc.perform(post("/api/v1/session/mfa/activate")
                            .session(session)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"000000\"}"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("MFA_INVALID"));
        }
        mvc.perform(post("/api/v1/session/mfa/activate")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"000000\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("MFA_THROTTLED"));
    }

    @Test
    void disableAttemptsShareTheSameCodeBudget() throws Exception {
        String login = "mfa-disable-throttle-" + UUID.randomUUID();
        createUser(login, "OBSERVER");
        MockHttpSession session = new MockHttpSession();
        login(session, login, "member-secret-long", null);
        rotate(session, "member-secret-long", "member-secret-two");
        String secret = enroll(session);
        activate(session, codeAt(secret, 0));

        for (int attempt = 0; attempt < LoginThrottle.MAX_FAILURES; attempt++) {
            mvc.perform(post("/api/v1/session/mfa/disable")
                            .session(session)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"000000\"}"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("MFA_INVALID"));
        }
        mvc.perform(post("/api/v1/session/mfa/disable")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"000000\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("MFA_THROTTLED"));
    }

    @Test
    void anOwnerResetEndsTheMembersSessionsAndMakesThemEnrollAgain() throws Exception {
        String login = "mfa-reset-" + UUID.randomUUID();
        String userId = createUser(login, "OPERATOR");
        MockHttpSession member = new MockHttpSession();
        login(member, login, "member-secret-long", null);
        rotate(member, "member-secret-long", "member-secret-two");
        String secret = enroll(member);
        activate(member, codeAt(secret, 0));

        mvc.perform(post("/api/v1/users/mfa/reset")
                        .session(ensureTheAdministrator())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + userId + "\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/session").session(member)).andExpect(status().isUnauthorized());

        MockHttpSession again = new MockHttpSession();
        MvcResult result = login(again, login, "member-secret-two", null);
        assertThat(result.getResponse().getContentAsString()).contains("\"mfaEnrollmentRequired\":true");
        assertThat(audit.chainAfter(TenantId.STANDALONE, 0, 200).stream()
                        .map(entry -> entry.event().action())
                        .toList())
                .contains("identity.mfa.reset");
    }

    @Test
    void aNonOwnerCannotResetSomebodysFactor() throws Exception {
        String login = "mfa-observer-reset-" + UUID.randomUUID();
        String userId = createUser(login, "OBSERVER");
        MockHttpSession observer = new MockHttpSession();
        login(observer, login, "member-secret-long", null);
        rotate(observer, "member-secret-long", "member-secret-two");

        mvc.perform(post("/api/v1/users/mfa/reset")
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + userId + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    private MockHttpSession ensureTheAdministrator() throws Exception {
        ensureTheAdministratorCanAdminister();
        return adminSession;
    }

    private MvcResult login(MockHttpSession session, String login, String password, String code) throws Exception {
        return mvc.perform(post("/api/v1/login")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(login, password, code)))
                .andExpect(status().isOk())
                .andReturn();
    }

    private static String loginBody(String login, String password, String code) {
        return "{\"loginName\":\"" + login + "\",\"password\":\"" + password + "\""
                + (code == null ? "" : ",\"code\":\"" + code + "\"") + "}";
    }

    private void rotate(MockHttpSession session, String current, String replacement) throws Exception {
        mvc.perform(post("/api/v1/session/password")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + current + "\",\"newPassword\":\"" + replacement + "\"}"))
                .andExpect(status().isNoContent());
    }

    private String createUser(String login, String role) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/users")
                        .session(ensureTheAdministrator())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"displayName\":\"" + login
                                + "\",\"password\":\"member-secret-long\",\"roles\":[\"" + role + "\"]}"))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }

    private String enroll(MockHttpSession session) throws Exception {
        MvcResult result = mvc.perform(
                        post("/api/v1/session/mfa/enroll").session(session).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.secret");
    }

    private void activate(MockHttpSession session, String code) throws Exception {
        mvc.perform(post("/api/v1/session/mfa/activate")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isNoContent());
    }

    /** Offset from the current step, because activation spends the current one and a replay is refused. */
    private static String codeAt(String base32Secret, int offset) {
        byte[] secret = Base32.decode(base32Secret);
        return Totp.code(secret, Totp.stepAt(Instant.now()) + offset);
    }
}
