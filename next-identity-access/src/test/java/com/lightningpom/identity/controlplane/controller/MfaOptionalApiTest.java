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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.security.Base32;
import com.lightningpom.core.security.Totp;
import java.time.Instant;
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
 * The default product policy: MFA is off until the account enables it, and an enabled factor is the only thing
 * that challenges later sign-ins.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=optional_admin",
            "lightningpom.security.bootstrap-admin-password=optional-admin-secret",
            "lightningpom.mfa.key=AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="
        })
class MfaOptionalApiTest {

    private static final String DATABASE = "target/mfa-optional-api-test-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "optional_admin";
    private static final String ADMIN_SECRET = "optional-admin-secret";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private MfaStore mfa;

    @Test
    void signInIsPlainUntilTheAccountEnablesAndLaterDisablesTheFactor() throws Exception {
        MockHttpSession initial = new MockHttpSession();
        MvcResult initialLogin = mvc.perform(post("/api/v1/login")
                        .session(initial)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(ADMIN_SECRET, null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaEnrollmentRequired").value(false))
                .andReturn();
        UUID adminId = UUID.fromString(JsonPath.read(initialLogin.getResponse().getContentAsString(), "$.id"));
        mvc.perform(get("/api/v1/tenants").session(initial)).andExpect(status().isOk());

        String secret = enroll(initial);
        activate(initial, codeAt(secret, 0));

        MockHttpSession challenged = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(challenged)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(ADMIN_SECRET, null)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MFA_REQUIRED"));
        long nextStep = mfa.find(adminId).orElseThrow().lastUsedStep() + 1;
        String disableCode = Totp.code(Base32.decode(secret), nextStep);
        mvc.perform(post("/api/v1/session/mfa/disable")
                        .session(initial)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + disableCode + "\"}"))
                .andExpect(status().isNoContent());

        MockHttpSession afterDisable = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(afterDisable)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(ADMIN_SECRET, null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaEnrolled").value(false));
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

    private static String loginBody(String password, String code) {
        return "{\"loginName\":\"" + ADMIN + "\",\"password\":\"" + password + "\""
                + (code == null ? "" : ",\"code\":\"" + code + "\"") + "}";
    }

    private static String codeAt(String base32Secret, int offset) {
        byte[] secret = Base32.decode(base32Secret);
        return Totp.code(secret, Totp.stepAt(Instant.now()) + offset);
    }
}
