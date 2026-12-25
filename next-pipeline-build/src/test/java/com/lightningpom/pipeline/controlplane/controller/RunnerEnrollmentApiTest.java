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
package com.lightningpom.pipeline.controlplane.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.enroll.EnrollmentCode;
import com.lightningpom.session.SessionPaths;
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
 * The runner's door over real HTTP. The two properties worth pinning at this layer are the agent
 * enrollment's own - no session and no CSRF token, because the joining machine has neither - plus the one
 * that is new: the row this route creates is a RUNNER, so the fleet read does not grow and the build
 * domain's roster does.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=runner_admin",
            "lightningpom.security.bootstrap-admin-password=runner-operator-secret"
        })
class RunnerEnrollmentApiTest {

    /** Unique per run: the machine name and the key are unique constraints, and a leftover database answers 409. */
    private static final String DATABASE = "target/runner-enrollment-api-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static String key() {
        return "302a300506032b6570032100" + UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private EnrollmentCodeStore codes;

    @Autowired
    private AgentStore agents;

    /** The same minting call the agent's screen makes: a code does not know what will present it. */
    private String mint(String name) throws Exception {
        MockHttpSession owner =
                PipelineBoundaryAuth.session(java.util.UUID.randomUUID(), TenantId.STANDALONE, Role.OWNER);
        MvcResult minted = mvc.perform(post("/api/v1/enrollment-codes")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentName\":\"" + name + "\",\"ttlSeconds\":600}"))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(minted.getResponse().getContentAsString(), "$.code");
    }

    @Test
    void aRunnerEnrollsWithoutASessionAndTheRowIsARunnerTheFleetDoesNotShow() throws Exception {
        String secret = mint("build-runner-01");

        MvcResult enrolled = mvc.perform(post(SessionPaths.RUNNER_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + secret + "\",\"publicKey\":\"" + key()
                                + "\",\"runnerVersion\":\"1.0.0\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.runnerId").isNotEmpty())
                .andReturn();

        String runnerId = JsonPath.read(enrolled.getResponse().getContentAsString(), "$.runnerId");
        assertThat(runnerId).isNotBlank();
        assertThat(codes.find(EnrollmentCode.digestOf(secret)).orElseThrow().isRedeemed())
                .isTrue();

        var runner = agents.findByName(TenantId.STANDALONE, "build-runner-01").orElseThrow();
        assertThat(runner.kind()).isEqualTo(SubjectKind.RUNNER);
        assertThat(runner.id().toString()).isEqualTo(runnerId);
        // The fleet read is the one the console's machine screen renders: a build runner is not on it.
        // Counts stay relative: this class's two cases share one database.
        assertThat(agents.list(TenantId.STANDALONE)).isEmpty();
        assertThat(agents.listRunners(TenantId.STANDALONE))
                .extracting(row -> row.id().toString())
                .contains(runnerId);
    }

    @Test
    void aSpentCodeAnswersTheSameRefusalWhateverTheEndpoint() throws Exception {
        String secret = mint("build-runner-02");
        String body = "{\"code\":\"" + secret + "\",\"publicKey\":\"" + key() + "\",\"runnerVersion\":\"1.0.0\"}";

        mvc.perform(post(SessionPaths.RUNNER_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());

        String secondPresenter =
                "{\"code\":\"" + secret + "\",\"publicKey\":\"" + key() + "\",\"runnerVersion\":\"1.0.0\"}";
        mvc.perform(post(SessionPaths.RUNNER_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(secondPresenter))
                // The refusal never explains itself - spent, unknown and expired answer alike (401,
                // like a bad password), the same sentence the agent's door gives.
                .andExpect(status().isUnauthorized());
    }
}
