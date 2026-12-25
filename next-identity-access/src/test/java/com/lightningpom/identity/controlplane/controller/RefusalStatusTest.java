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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantAlreadyExistsException;
import com.lightningpom.core.identity.TenantStore;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * A tenant id that is already registered is answered as a conflict, not left to surface as a 500.
 *
 * <p>The store below is a stub on purpose: a collision needs the minted uuid to repeat, which a test cannot
 * provoke through the real store; the assertion is about the refusal's status, not about id generation.
 * The command-channel refusals that used to share this class move with the command routes to the asset
 * service's own tests.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=status_admin",
            "lightningpom.security.bootstrap-admin-password=status-secret-long"
        })
class RefusalStatusTest {

    private static final String DATABASE = "target/refusal-status-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @TestConfiguration
    static class Refusals {

        @Bean
        @Primary
        TenantStore collidingTenants() {
            return new TenantStore() {
                @Override
                public void create(TenantId tenant, String displayName, Instant at) {
                    if (TenantId.STANDALONE.equals(tenant)) {
                        return; // the bootstrap tenant is seeded at startup and is not the point here
                    }
                    throw new TenantAlreadyExistsException(tenant);
                }

                @Override
                public Optional<String> displayNameOf(TenantId tenant) {
                    return Optional.empty();
                }
            };
        }
    }

    @Test
    void aTenantIdAlreadyRegisteredIsAConflictNotAServerError() throws Exception {
        MockHttpSession admin = signIn();

        mvc.perform(post("/api/v1/tenants")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"plant two\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(containsString("already exists")));
    }

    private MockHttpSession signIn() throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"status_admin\",\"password\":\"status-secret-long\"}"))
                .andExpect(status().isOk());
        return session;
    }
}
