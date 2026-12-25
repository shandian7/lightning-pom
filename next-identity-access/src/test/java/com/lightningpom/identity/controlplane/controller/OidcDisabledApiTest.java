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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * OIDC with no issuer configured - the state a fresh deployment is in, and the one the enabled suites
 * never see. The routes answer with declared statuses (404 for unconfigured, 503 for an unreachable
 * issuer), and this class exists because those statuses used to arrive as 500 INTERNAL_ERROR instead:
 * the advice's generic handler ran ahead of Spring's own status resolver, so the first person to click
 * "sign in with SSO" on a new install got a server error for a configuration fact.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=oidc_absent_admin",
            "lightningpom.security.bootstrap-admin-password=oidc-absent-secret"
        })
class OidcDisabledApiTest {

    private static final String DATABASE = "target/oidc-disabled-api-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Test
    void anUnconfiguredDeploymentAnswers404Not500OnTheAuthorizeRoute() throws Exception {
        mvc.perform(get("/api/v1/oidc/authorize"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.error").value(Matchers.containsString("OIDC is not configured")));
    }

    @Test
    void theStatusRouteStillAnswersSoTheButtonNeverAppears() throws Exception {
        mvc.perform(get("/api/v1/oidc/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
    }
}
