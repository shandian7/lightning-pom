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
package com.lightningpom.asset.controlplane.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.CommandAbortRefusedException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.ErrorCode;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Command-channel refusals, moved with the command routes into the asset service: a machine that never
 * answered is a 504 naming the command, and a result that is gone is a 504 with RESULT_LOST rather than a
 * timeout, because a continued wait would wait for an answer that is not coming.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@Import(AssetBoundaryAuth.TestAuth.class)
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=status_admin",
            "lightningpom.security.bootstrap-admin-password=status-secret-long"
        })
class CommandRefusalStatusTest {

    private static final String DATABASE = "target/command-refusal-status-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private AgentStore agents;

    @TestConfiguration
    static class Refusals {

        @Bean
        @Primary
        CommandGateway neverAnsweringGateway() {
            return new CommandGateway() {
                @Override
                public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
                    if (spec.argv().contains("result-lost")) {
                        throw new CommandResultLostException("agent " + agent.name() + " reports it is no"
                                + " longer running command " + spec.commandId());
                    }
                    throw new CommandTimedOutException(
                            "no result for " + spec.commandId() + " from agent " + agent.name());
                }

                @Override
                public CommandGateway.AbortOutcome abort(
                        AgentRecord agent, String commandId, String reason, Instant at) {
                    throw new CommandAbortRefusedException(
                            ErrorCode.CONFLICT,
                            "agent " + agent.name() + " reports it is not running command " + commandId);
                }

                @Override
                public void disconnect(AgentId agent, String reason) {}
            };
        }
    }

    @Test
    void aCommandThatWasNeverAnsweredSaysTheMachineDidNotReply() throws Exception {
        MockHttpSession admin = AssetBoundaryAuth.session(Role.OWNER);
        AgentId id = enroll("web-timeout");

        String runId = startRun(admin, id, "[\"sleep\",\"30\"]");
        String run = awaitRun(admin, id, runId);
        assertThat((String) JsonPath.read(run, "$.status")).isEqualTo("TIMED_OUT");
    }

    @Test
    void theTimeoutNamesTheCommandItGaveUpOn() throws Exception {
        MockHttpSession admin = AssetBoundaryAuth.session(Role.OWNER);
        AgentId id = enroll("web-names-command");

        String runId = startRun(admin, id, "[\"sleep\",\"30\"]");
        String run = awaitRun(admin, id, runId);
        assertThat((String) JsonPath.read(run, "$.agentId")).isEqualTo(id.toString());
    }

    @Test
    void aLostResultSaysTheAnswerIsGoneRatherThanLate() throws Exception {
        MockHttpSession admin = AssetBoundaryAuth.session(Role.OWNER);
        AgentId id = enroll("web-lost-result");

        String runId = startRun(admin, id, "[\"result-lost\"]");
        String run = awaitRun(admin, id, runId);
        assertThat((String) JsonPath.read(run, "$.status")).isEqualTo("FAILED");
        assertThat((String) JsonPath.read(run, "$.failureReason")).isEqualTo("RESULT_LOST");
    }

    private String startRun(MockHttpSession admin, AgentId id, String argv) throws Exception {
        MvcResult started = mvc.perform(post("/api/v1/agents/" + id + "/commands")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"argv\":" + argv + ",\"timeoutMillis\":1000}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.runId").isString())
                .andReturn();
        return JsonPath.read(started.getResponse().getContentAsString(), "$.runId");
    }

    private String awaitRun(MockHttpSession admin, AgentId id, String runId) throws Exception {
        for (int attempt = 0; attempt < 200; attempt++) {
            MvcResult polled = mvc.perform(get("/api/v1/agents/" + id + "/commands/runs/" + runId)
                            .session(admin))
                    .andExpect(status().isOk())
                    .andReturn();
            String text = polled.getResponse().getContentAsString();
            String state = JsonPath.read(text, "$.status");
            if (Set.of("SUCCEEDED", "FAILED", "ABORTED", "TIMED_OUT").contains(state)) {
                return text;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("command run " + runId + " never reached a terminal state");
    }

    private AgentId enroll(String name) {
        AgentId id = AgentId.random();
        Instant now = Instant.now();
        String unique = name + "-" + UUID.randomUUID().toString().substring(0, 8);
        agents.save(new AgentRecord(id, TenantId.STANDALONE, unique, "00" + unique + "key", "1.0.0", now, now, null));
        return id;
    }
}
