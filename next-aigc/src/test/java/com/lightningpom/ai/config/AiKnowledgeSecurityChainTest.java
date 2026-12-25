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
package com.lightningpom.ai.config;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The aigc service's own request chain, asserted at the HTTP boundary.
 *
 * <p>The split left this service without a chain at all, so every route answered 401 and the controllers'
 * {@code @AuthenticationPrincipal} was null. These tests state the caller at the boundary - the same
 * authenticated {@link Principal} the real chain reads from the forwarded session - to prove an anonymous
 * call cannot reach a controller, a signed-in call arrives with a real principal, and the health probe is
 * open. They also boot the whole context, which is what the MCP tool registries need in order to exist.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest
class AiKnowledgeSecurityChainTest {

    @Autowired
    private MockMvc mvc;

    @Test
    void anAnonymousCallIsRefusedWithTheContractsOneField() throws Exception {
        mvc.perform(get("/api/v1/kb/datasets"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("NOT_SIGNED_IN"));
    }

    @Test
    void aSignedInCallReadsTheCallerFromTheSession() throws Exception {
        mvc.perform(get("/api/v1/kb/datasets").with(authentication(owner()))).andExpect(status().isOk());
    }

    @Test
    void theHealthProbeNeedsNoSession() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    private static UsernamePasswordAuthenticationToken owner() {
        Principal caller = new Principal(UUID.randomUUID().toString(), TenantId.STANDALONE, Set.of(Role.OWNER));
        return new UsernamePasswordAuthenticationToken(
                caller,
                "n/a",
                caller.roles().stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role.name()))
                        .toList());
    }
}
