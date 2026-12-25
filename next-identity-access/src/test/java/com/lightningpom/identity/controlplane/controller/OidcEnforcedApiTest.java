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

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.security.Base32;
import com.lightningpom.core.security.Totp;
import com.lightningpom.identity.tck.support.OidcTestProvider;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
 * OIDC with MFA enforcement on - the combination the other OIDC class deliberately leaves off.
 *
 * <p>With {@code enforce-required-roles=true} a privileged account that has no factor is confined to the
 * enrollment routes, and the explicit bind route is a work route, so it is confined too. Once the account is
 * enrolled and bound, an OIDC sign-in still owes the second factor: the callback opens a restricted session,
 * not a working one, and only the code card opens the rest.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=oidc_enforced_admin",
            "lightningpom.security.bootstrap-admin-password=oidc-enforced-secret",
            "lightningpom.mfa.enforce-required-roles=true",
            "lightningpom.mfa.key=AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="
        })
class OidcEnforcedApiTest {

    private static final String DATABASE = "target/oidc-enforced-api-test-" + UUID.randomUUID() + ".db";
    private static final OidcTestProvider IDP = OidcTestProvider.start();
    private static final String CLIENT = "client-1";
    private static final String ADMIN = "oidc_enforced_admin";
    private static final String ADMIN_SECRET = "oidc-enforced-secret";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
        registry.add("lightningpom.oidc.issuer", IDP::issuer);
        registry.add("lightningpom.oidc.client-id", () -> CLIENT);
        registry.add("lightningpom.oidc.client-secret", () -> "secret");
        registry.add("lightningpom.oidc.redirect-uri", () -> IDP.issuer() + "/callback");
        registry.add("lightningpom.oidc.display-name", () -> "Enforced SSO");
    }

    @Autowired
    private MockMvc mvc;

    private static MockHttpSession adminSession;
    private static String adminTotpSecret;

    @BeforeAll
    static void cleanDatabase() throws IOException {
        Files.deleteIfExists(Path.of(DATABASE));
    }

    @AfterAll
    static void stopProvider() {
        IDP.close();
    }

    @BeforeEach
    void ensureTheAdministratorCanAdminister() throws Exception {
        if (adminSession != null) {
            return;
        }
        MockHttpSession session = new MockHttpSession();
        login(session, ADMIN, ADMIN_SECRET, null);
        adminTotpSecret = enroll(session);
        activate(session, codeAt(adminTotpSecret, 0));
        adminSession = session;
    }

    /**
     * The enrollment guard's reach over the OIDC surface: a privileged account without a factor cannot work,
     * and it cannot start an explicit bind either - the bind route is not on the allow-list, so the confinement
     * the password routes get extends to the external-identity door.
     */
    @Test
    void anUnenrolledPrivilegedAccountCannotWorkOrStartABind() throws Exception {
        String login = "oidc-enforced-unenrolled-" + UUID.randomUUID();
        createUser(login, "OWNER");
        MockHttpSession session = new MockHttpSession();
        login(session, login, "member-secret-long", null);
        rotate(session, "member-secret-long", "member-secret-two");

        mvc.perform(get("/api/v1/tenants").session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MFA_ENROLLMENT_REQUIRED"));
        mvc.perform(post("/api/v1/me/oidc-bind").session(session).with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MFA_ENROLLMENT_REQUIRED"));
    }

    /**
     * The full combination: enroll, bind explicitly, then sign in through the issuer in a fresh browser. The
     * callback answers {@code /?oidc=mfa}, the session is real but confined to the code card, and only a verified
     * code opens the work routes - enforcement does not stop at the password door.
     */
    @Test
    void anOidcSignInOfAPrivilegedAccountStillOwesItsSecondFactor() throws Exception {
        String login = "oidc-enforced-enrolled-" + UUID.randomUUID();
        createUser(login, "OWNER");
        MockHttpSession owner = new MockHttpSession();
        login(owner, login, "member-secret-long", null);
        rotate(owner, "member-secret-long", "member-secret-two");
        String secret = enroll(owner);
        activate(owner, codeAt(secret, 0));

        String subject = "subject-enforced-" + UUID.randomUUID();
        MvcResult started = mvc.perform(
                        post("/api/v1/me/oidc-bind").session(owner).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        Map<String, String> bindQuery = query(read(started, "$.redirectUrl"));
        IDP.nextToken(IDP.idToken(bindQuery.get("nonce"), subject, "not-the-local-name", null, false, CLIENT));
        mvc.perform(get("/api/v1/oidc/callback")
                        .session(owner)
                        .param("code", "good-code")
                        .param("state", bindQuery.get("state")))
                .andExpect(redirectedUrl("/?oidc=bound"));

        MockHttpSession browser = new MockHttpSession();
        MvcResult authorized = mvc.perform(get("/api/v1/oidc/authorize").session(browser))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        Map<String, String> signInQuery = query(authorized.getResponse().getRedirectedUrl());
        IDP.nextToken(IDP.idToken(signInQuery.get("nonce"), subject, "somebody-else", null, false, CLIENT));
        mvc.perform(get("/api/v1/oidc/callback")
                        .session(browser)
                        .param("code", "good-code")
                        .param("state", signInQuery.get("state")))
                .andExpect(redirectedUrl("/?oidc=mfa"));

        mvc.perform(get("/api/v1/session").session(browser))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaVerifyRequired").value(true));
        mvc.perform(get("/api/v1/tenants").session(browser))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MFA_VERIFICATION_REQUIRED"));

        mvc.perform(post("/api/v1/session/mfa/verify")
                        .session(browser)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + codeAt(secret, 1) + "\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/tenants").session(browser)).andExpect(status().isOk());
    }

    private MvcResult login(MockHttpSession session, String login, String password, String code) throws Exception {
        return mvc.perform(post("/api/v1/login")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + password + "\""
                                + (code == null ? "" : ",\"code\":\"" + code + "\"") + "}"))
                .andExpect(status().isOk())
                .andReturn();
    }

    private void rotate(MockHttpSession session, String current, String replacement) throws Exception {
        mvc.perform(post("/api/v1/session/password")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + current + "\",\"newPassword\":\"" + replacement + "\"}"))
                .andExpect(status().isNoContent());
    }

    private void createUser(String login, String role) throws Exception {
        mvc.perform(post("/api/v1/users")
                        .session(adminSession)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"displayName\":\"" + login
                                + "\",\"password\":\"member-secret-long\",\"roles\":[\"" + role + "\"]}"))
                .andExpect(status().isCreated());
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

    private static String read(MvcResult result, String path) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(), path);
    }

    private static Map<String, String> query(String url) {
        Map<String, String> out = new LinkedHashMap<>();
        String raw = URI.create(url).getRawQuery();
        for (String pair : raw.split("&")) {
            int split = pair.indexOf('=');
            out.put(
                    URLDecoder.decode(pair.substring(0, split), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(split + 1), StandardCharsets.UTF_8));
        }
        return out;
    }
}
