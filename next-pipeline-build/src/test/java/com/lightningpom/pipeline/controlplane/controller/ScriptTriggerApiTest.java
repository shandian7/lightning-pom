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
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.CommandOutputSink;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.script.ScriptTriggerTokens;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.ScriptRunOutcome;
import com.lightningpom.pipeline.client.CommandRun;
import com.lightningpom.pipeline.client.RunScriptUseCase;
import com.lightningpom.pipeline.client.Script;
import com.lightningpom.pipeline.client.ScriptStore;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The public trigger door {@code POST /api/v1/script-triggers/run}, as the pipeline service owns it after the
 * split: the operator-facing management routes moved to identity-access, while the token-bearing door and the
 * script lookup it makes over the asset-operations port stayed here.
 *
 * <p>The trigger rows are seeded through the store and the script read is stubbed at the service boundary, so
 * the suite exercises what this service decides: token resolution, revocation, the creator's current rights,
 * the row's own interval, and the no-session/no-CSRF shape the chain must allow.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest
class ScriptTriggerApiTest {

    private static final String DATABASE = "target/script-trigger-api-test-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "pipeline_admin";
    private static final String ADMIN_SECRET = "trigger-secret-long";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ScriptTriggerStore triggers;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ScriptStub scripts;

    @Autowired
    private RunStub runs;

    @TestConfiguration
    static class Stubs {

        // The bean methods are deliberately not named after the port: the production client configuration
        // now declares its own scriptStore/runScriptUseCase (unwired remote clients), and two bean
        // definitions may not share a name. The primary marker is what makes these win for injection.
        @Bean
        @Primary
        ScriptStub stubScriptStore() {
            return new ScriptStub();
        }

        @Bean
        @Primary
        RunStub stubRunScriptUseCase() {
            return new RunStub();
        }
    }

    @BeforeEach
    void seedTheCreatorAndBuiltinRoles() {
        Instant now = Instant.now();
        PipelineTestRbac.seedBuiltinRoles(jdbc, TenantId.STANDALONE, now);
        if (users.findByLogin(ADMIN).isEmpty()) {
            users.save(
                    UserAccount.local(
                            PipelineBoundaryAuth.idFor(ADMIN),
                            ADMIN,
                            "Pipeline Admin",
                            hasher.hash(ADMIN_SECRET.toCharArray()),
                            now),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    now);
        }
    }

    @Test
    void thePublicDoorRunsTheScriptWithNoSessionAndNoCsrfToken() throws Exception {
        UUID scriptId = UUID.randomUUID();
        scripts.present(scriptId);
        AgentId agent = AgentId.random();
        String token = seedTrigger(
                scriptId, agent, "run", 60, PipelineBoundaryAuth.idFor(ADMIN).toString());

        mvc.perform(post("/api/v1/script-triggers/run")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.scriptId").value(scriptId.toString()))
                .andExpect(jsonPath("$.agentId").value(agent.toString()))
                .andExpect(jsonPath("$.runId").isString());

        RunStub.Call call = runs.last.get();
        assertThat(call.scriptId()).isEqualTo(scriptId);
        assertThat(call.agentId()).isEqualTo(agent);
        assertThat(call.variables()).containsEntry("env", "prod");
    }

    @Test
    void anUnknownTokenIsOneRefusalThatNamesNoReason() throws Exception {
        mvc.perform(post("/api/v1/script-triggers/run")
                        .header("Authorization", "Bearer st_not_a_real_token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SCRIPT_TRIGGER_REJECTED"))
                .andExpect(jsonPath("$.error").value(containsString("not accepted")));

        mvc.perform(post("/api/v1/script-triggers/run")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SCRIPT_TRIGGER_REJECTED"));
    }

    @Test
    void aRevokedTriggerIsRefusedByTheSameAnswerAsAnUnknownOne() throws Exception {
        UUID scriptId = UUID.randomUUID();
        scripts.present(scriptId);
        AgentId agent = AgentId.random();
        String token = seedTrigger(
                scriptId, agent, "closed", 60, PipelineBoundaryAuth.idFor(ADMIN).toString());

        UUID triggerId = triggers.findByTokenHash(ScriptTriggerTokens.digest(token))
                .orElseThrow()
                .id();
        assertThat(triggers.revoke(TenantId.STANDALONE, scriptId, triggerId, Instant.now()))
                .isTrue();

        mvc.perform(post("/api/v1/script-triggers/run")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SCRIPT_TRIGGER_REJECTED"));
    }

    @Test
    void theRowsOwnIntervalAnswersWithAThrottle() throws Exception {
        UUID scriptId = UUID.randomUUID();
        scripts.present(scriptId);
        String token = seedTrigger(
                scriptId,
                AgentId.random(),
                "throttle",
                3600,
                PipelineBoundaryAuth.idFor(ADMIN).toString());

        mvc.perform(post("/api/v1/script-triggers/run")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isAccepted());

        mvc.perform(post("/api/v1/script-triggers/run")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("SCRIPT_TRIGGER_THROTTLED"))
                .andExpect(jsonPath("$.error").value(containsString("3600")));
    }

    @Test
    void aCreatorWhoLostTheRightToDispatchIsForbiddenNotUnauthorized() throws Exception {
        UUID scriptId = UUID.randomUUID();
        scripts.present(scriptId);
        String token = seedTrigger(
                scriptId, AgentId.random(), "forbidden", 60, UUID.randomUUID().toString());

        mvc.perform(post("/api/v1/script-triggers/run")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SCRIPT_TRIGGER_FORBIDDEN"));
    }

    @Test
    void aTriggerWhoseScriptIsGoneAnswersLikeAnUnknownToken() throws Exception {
        UUID scriptId = UUID.randomUUID();
        String token = seedTrigger(
                scriptId,
                AgentId.random(),
                "gone",
                60,
                PipelineBoundaryAuth.idFor(ADMIN).toString());

        mvc.perform(post("/api/v1/script-triggers/run")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SCRIPT_TRIGGER_REJECTED"));
    }

    private String seedTrigger(UUID scriptId, AgentId agent, String name, int interval, String createdBy) {
        String token = ScriptTriggerTokens.mint();
        triggers.create(new ScriptTrigger(
                UUID.randomUUID(),
                TenantId.STANDALONE,
                scriptId,
                name,
                ScriptTriggerTokens.digest(token),
                ScriptTriggerTokens.prefix(token),
                agent,
                Map.of("env", "prod"),
                interval,
                null,
                null,
                null,
                Instant.now(),
                createdBy));
        return token;
    }

    /** The script lookup port, stubbed to the set of scripts this suite seeded. */
    static final class ScriptStub implements ScriptStore {

        private final Set<UUID> present = ConcurrentHashMap.newKeySet();

        void present(UUID scriptId) {
            present.add(scriptId);
        }

        @Override
        public Optional<Script> find(TenantId tenant, UUID id) {
            return present.contains(id) ? Optional.of(new Script(id, ScriptKind.SHELL)) : Optional.empty();
        }
    }

    /** The script executor port; the door's assertions are about the call it would have made. */
    static final class RunStub implements RunScriptUseCase {

        final AtomicReference<Call> last = new AtomicReference<>();

        @Override
        public ScriptRunOutcome run(
                Principal caller,
                UUID scriptId,
                AgentId agentId,
                Map<String, String> variables,
                Map<String, String> secretRefs,
                Long timeoutMillis,
                Instant now) {
            throw new UnsupportedOperationException("the public door starts asynchronously");
        }

        @Override
        public CommandRun start(
                Principal caller,
                UUID scriptId,
                AgentId agentId,
                Map<String, String> variables,
                Map<String, String> secretRefs,
                Long timeoutMillis,
                Instant now) {
            last.set(new Call(caller.id(), scriptId, agentId, variables));
            return new CommandRun(UUID.randomUUID(), "cmd-" + scriptId, CommandRunStatus.RUNNING, null, null, 0, 0);
        }

        @Override
        public AsyncScriptRun startTracked(
                Principal caller,
                UUID scriptId,
                AgentId agentId,
                Map<String, String> variables,
                Map<String, String> secretRefs,
                Long timeoutMillis,
                Map<String, String> environment,
                Instant now,
                Runnable onTerminal,
                CommandOutputSink outputSink) {
            throw new UnsupportedOperationException("the public door starts asynchronously");
        }

        record Call(String callerId, UUID scriptId, AgentId agentId, Map<String, String> variables) {}
    }
}
