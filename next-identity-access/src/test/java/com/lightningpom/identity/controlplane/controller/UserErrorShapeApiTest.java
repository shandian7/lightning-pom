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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The account door's own refusal shapes, split out of the monolith-era ops suite that used to carry them.
 *
 * <p>Those three cases were written against {@code /api/v1/users} and the session routes while they all lived
 * in one process. The users and session doors belong to this service now, so the assertions live here; the
 * rest of that suite moved to the gateway, which owns {@code /api/v1/ops/**}.
 */
class UserErrorShapeApiTest extends UserApiSupport {

    private static final String DATABASE = "target/userErrorShapeApiTest-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        UserApiSupport.datasource(registry, DATABASE);
    }

    @Test
    void aWrongMethodIsRefusedSayingWhichMethodTheRouteTakes() throws Exception {
        mvc.perform(get("/api/v1/users/disable").session(admin))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.error").value("GET is not the method this route takes; it takes POST"));
    }

    @Test
    void aWrongContentTypeIsRefusedSayingWhatTheRouteReads() throws Exception {
        String answered = mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("somebody"))
                .andExpect(status().isUnsupportedMediaType())
                .andReturn()
                .getResponse()
                .getContentAsString();

        // pinned whole, not as a prefix: the JSON routes of this delivery read exactly one type, so there is
        // nothing framework-dependent in this sentence to leave out (asserting on the field would hide the
        // envelope, and the envelope is the thing a monitor parses)
        assertThat(answered)
                .isEqualTo(
                        "{\"error\":\"text/plain is not a content type this route reads; it reads application/json\",\"code\":\"WRONG_CONTENT_TYPE\"}");
    }

    /**
     * The decided shape of the password-change gate, run through this service's own doors: an account created
     * by somebody else's hand owes a rotation, is refused any other route until it replaces the secret, and is
     * then usable by the credential its holder chose rather than the one an operator issued.
     */
    @Test
    void anAccountThatOwesItsPasswordChangeIsRefusedUntilItRotates() throws Exception {
        String login = "gate." + UUID.randomUUID().toString().substring(0, 8);
        String issued = "an-admin-chosen-secret";
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + issued + "\","
                                + "\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isCreated());

        MockHttpSession machine = signInExpecting(login, issued, true);
        mvc.perform(get("/api/v1/tenants/members").session(machine))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("/api/v1/session/password")));

        String chosen = "the-holder-chose-this-one";
        mvc.perform(post("/api/v1/session/password")
                        .session(machine)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + issued + "\",\"newPassword\":\"" + chosen + "\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/tenants/members").session(machine)).andExpect(status().isOk());
        // the account is usable by the credential its own holder chose, not the one an operator issued
        mvc.perform(get("/api/v1/tenants/members").session(signIn(login, chosen)))
                .andExpect(status().isOk());
    }
}
