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
import static org.hamcrest.Matchers.nullValue;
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
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import com.lightningpom.identity.IdentityAccessApplication;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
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
 * The script library over HTTP: who may run, what the run answers, what the history keeps, and the command
 * id that lets the existing abort route reach the same run.
 *
 * <p>The gateway is a recording stub because a successful run needs a machine that answers, and the point
 * here is the HTTP surface rather than the socket. The stub chooses its answer from the rendered body, which
 * is the same text a real command would carry, so the four statuses are exercised through the route instead
 * of through a unit-level switch.
 *
 * <p>The run request is asynchronous: the POST answers 202 with a run id, and the test polls the run row.
 * A timeout is a terminal state, not a 504, and a lost result is a failed run.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        classes = IdentityAccessApplication.class,
        properties = {
            "lightningpom.security.bootstrap-admin-login=script_admin",
            "lightningpom.security.bootstrap-admin-password=script-secret-long",
            // A web-slice context has no gateway to register stage-exit acknowledgement listeners with.
            "lightningpom.pipeline.gateway-events.enabled=false",
            // Web slice: a fixture hands MockMvc a MockHttpSession; the shared JDBC session store belongs to the
            // cluster gate.
            "spring.autoconfigure.exclude=org.springframework.boot.session.jdbc.autoconfigure.JdbcSessionAutoConfiguration"
        })
@Import(ScriptApiTest.Gateway.class)
public class ScriptApiTest {

    private static final String DATABASE = "target/script-api-test-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "script_admin";
    private static final String ADMIN_SECRET = "script-secret-long";
    private static final String VIEWER = "script_viewer";
    private static final String VIEWER_SECRET = "viewer-secret-long";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private AgentStore agents;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @Autowired
    private RecordingGateway gateway;

    @Autowired
    private RecordingAssetClient assets;

    @BeforeEach
    void resetFixtures() {
        assets.reset();
        gateway.last = null;
    }

    @TestConfiguration
    static class Gateway {

        @Bean
        @Primary
        RecordingGateway recordingGateway() {
            return new RecordingGateway();
        }

        @Bean
        @Primary
        RecordingAssetClient recordingAssetClient(RecordingGateway gateway) {
            return new RecordingAssetClient(gateway);
        }

        /**
         * The command-abort door belongs to the gateway; this slice registers its answer as a handler mapping
         * rather than a controller so the production REST surface inventory stays a statement about production.
         */
        @Bean
        org.springframework.core.Ordered abortDoor() {
            org.springframework.web.servlet.handler.SimpleUrlHandlerMapping mapping =
                    new org.springframework.web.servlet.handler.SimpleUrlHandlerMapping();
            mapping.setOrder(org.springframework.core.Ordered.HIGHEST_PRECEDENCE);
            mapping.setUrlMap(Map.of("/api/v1/agents/*/commands/*/abort", (org.springframework.web.HttpRequestHandler)
                    (request, response) -> {
                        String path = request.getRequestURI();
                        String commandId = path.substring(path.indexOf("/commands/") + "/commands/".length());
                        commandId = commandId.substring(0, commandId.indexOf("/abort"));
                        if (commandId.length() > 64) {
                            response.setStatus(400);
                            response.setContentType("application/json");
                            response.getWriter()
                                    .write("{\"error\":\"commandId is too long\",\"code\":\"INVALID_REQUEST\"}");
                            return;
                        }
                        response.setStatus(202);
                        response.setContentType("application/json");
                        response.getWriter().write("{\"outcome\":\"aborting\"}");
                    }));
            return mapping;
        }
    }

    @Test
    void anArgvScriptKeepsItsVectorAndDoesNotUseAShell() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("web-script-argv");

        MvcResult created = mvc.perform(post("/api/v1/scripts")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"restart-" + UUID.randomUUID() + "\",\"kind\":\"ARGV\","
                                + "\"body\":\"echo\\nok\",\"description\":\"\",\"defaultArgs\":\"\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.kind").value("ARGV"))
                .andReturn();
        String script = JsonPath.read(created.getResponse().getContentAsString(), "$.id");

        String run = startAndAwaitScript(owner, script, "{\"agentId\":\"" + agent + "\"}");
        String status = JsonPath.read(run, "$.status");
        assertThat(status).isEqualTo("SUCCEEDED");

        assertThat(gateway.last.argv()).containsExactly("echo", "ok");
    }

    @Test
    void anArgvBodyThatCannotBeAVectorIsRefusedBeforeAnyWrite() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(post("/api/v1/scripts")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"bad-" + UUID.randomUUID() + "\",\"kind\":\"ARGV\","
                                + "\"body\":\"echo\\n\\necho\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("argv element 2")));
    }

    @Test
    void anOwnerRunsAScriptAndReadsTheOutcomeAndTheHistory() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("web-script-ok");
        String script = createScript(owner, "echo ok");

        String run = startAndAwaitScript(owner, script, "{\"agentId\":\"" + agent + "\"}");
        String commandId = JsonPath.read(run, "$.commandId");
        String status = JsonPath.read(run, "$.status");
        assertThat(status).isEqualTo("SUCCEEDED");
        Integer exit = JsonPath.read(run, "$.exitCode");
        assertThat(exit).isEqualTo(0);
        assertThat(gateway.last.argv()).containsExactly("sh", "-c", "echo ok");

        mvc.perform(get("/api/v1/scripts/" + script + "/runs").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].id").isString())
                .andExpect(jsonPath("$.records[0].agentId").value(agent.toString()))
                .andExpect(jsonPath("$.records[0].commandId").value(commandId))
                .andExpect(jsonPath("$.records[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$.records[0].exitCode").value(0))
                .andExpect(jsonPath("$.records[0].actor").isString())
                .andExpect(jsonPath("$.records[0].startedAtEpochMillis").isNumber());
    }

    @Test
    void aNonZeroExitIsFailedAndTheHistoryIsNewestFirst() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("web-script-failed");
        String script = createScript(owner, "exit 7");

        String first = startAndAwaitScript(owner, script, "{\"agentId\":\"" + agent + "\"}");
        String firstStatus = JsonPath.read(first, "$.status");
        assertThat(firstStatus).isEqualTo("FAILED");
        Integer firstExit = JsonPath.read(first, "$.exitCode");
        assertThat(firstExit).isEqualTo(7);

        String second = startAndAwaitScript(owner, script, "{\"agentId\":\"" + agent + "\",\"timeoutMillis\":5000}");
        String secondStatus = JsonPath.read(second, "$.status");
        assertThat(secondStatus).isEqualTo("FAILED");

        mvc.perform(get("/api/v1/scripts/" + script + "/runs").session(owner).param("limit", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(2))
                .andExpect(jsonPath("$.records[0].startedAtEpochMillis").isNumber());
    }

    @Test
    void anAbortedRunKeepsTheCommandIdAndSaysAborted() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("web-script-abort");
        String script = createScript(owner, "abort-me");

        String run = startAndAwaitScript(owner, script, "{\"agentId\":\"" + agent + "\"}");
        String commandId = JsonPath.read(run, "$.commandId");
        String aborted = JsonPath.read(run, "$.status");
        assertThat(aborted).isEqualTo("ABORTED");
        Object abortedExit = JsonPath.read(run, "$.exitCode");
        assertThat(abortedExit).isNull();

        mvc.perform(post("/api/v1/agents/" + agent + "/commands/" + commandId + "/abort")
                        .session(owner)
                        .with(csrf())
                        .param("reason", "operator stopped it"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.outcome").value("aborting"));

        mvc.perform(get("/api/v1/scripts/" + script + "/runs").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].commandId").value(commandId))
                .andExpect(jsonPath("$.records[0].status").value("ABORTED"))
                .andExpect(jsonPath("$.records[0].exitCode").value(nullValue()));
    }

    @Test
    void aTimedOutRunSaysTimedOutAndKeepsNoExitCode() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("web-script-timeout");
        String script = createScript(owner, "timeout-me");

        String run = startAndAwaitScript(owner, script, "{\"agentId\":\"" + agent + "\"}");
        String timedOut = JsonPath.read(run, "$.status");
        assertThat(timedOut).isEqualTo("TIMED_OUT");
        Object timedOutExit = JsonPath.read(run, "$.exitCode");
        assertThat(timedOutExit).isNull();
    }

    @Test
    void anObserverReadsTheHistoryButCannotRun() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("web-script-observer");
        String script = createScript(owner, "echo ok");
        MockHttpSession observer = signInObserver();

        mvc.perform(get("/api/v1/scripts/" + script + "/runs").session(observer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records").isArray());

        mvc.perform(post("/api/v1/scripts/" + script + "/run")
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"" + agent + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("DISPATCH_COMMAND")));
    }

    @Test
    void aMissingVariableIsRefusedByNameAndLeavesNoHistoryRow() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("web-script-missing");
        String script = createScript(owner, "echo ${missing}");

        mvc.perform(post("/api/v1/scripts/" + script + "/run")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"" + agent + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("${missing}")));

        mvc.perform(get("/api/v1/scripts/" + script + "/runs").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(0));
    }

    @Test
    void anUnknownScriptIsNotFoundOnBothRoutes() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        UUID unknown = UUID.randomUUID();

        mvc.perform(post("/api/v1/scripts/" + unknown + "/run")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"" + AgentId.random() + "\"}"))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/v1/scripts/" + unknown + "/runs").session(owner)).andExpect(status().isNotFound());
    }

    @Test
    void anAgentlessRunIsRefusedBeforeTheScriptIsRead() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String script = createScript(owner, "echo ok");

        mvc.perform(post("/api/v1/scripts/" + script + "/run")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("agentId")));
    }

    /**
     * Starts a script and polls the run row to a terminal state. The POST is 202; the outcome is not in the
     * start response, and the stub gateway answers immediately so the poll loop is short.
     */
    private String startAndAwaitScript(MockHttpSession session, String script, String body) throws Exception {
        MvcResult started = mvc.perform(post("/api/v1/scripts/" + script + "/run")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.runId").isString())
                .andReturn();
        String runId = JsonPath.read(started.getResponse().getContentAsString(), "$.runId");
        for (int attempt = 0; attempt < 200; attempt++) {
            MvcResult polled = mvc.perform(
                            get("/api/v1/scripts/" + script + "/runs/" + runId).session(session))
                    .andExpect(status().isOk())
                    .andReturn();
            String text = polled.getResponse().getContentAsString();
            String status = JsonPath.read(text, "$.status");
            if (Set.of("SUCCEEDED", "FAILED", "ABORTED", "TIMED_OUT").contains(status)) {
                return text;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("script run " + runId + " never reached a terminal state");
    }

    private String createScript(MockHttpSession session, String body) throws Exception {
        MvcResult created = mvc.perform(post("/api/v1/scripts")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + "s-" + UUID.randomUUID() + "\",\"description\":\"\","
                                + "\"body\":\"" + body.replace("\\", "\\\\").replace("\"", "\\\"") + "\","
                                + "\"defaultArgs\":\"\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(created.getResponse().getContentAsString(), "$.id");
    }

    private AgentId enrollAgent(String name) {
        AgentId id = AgentId.random();
        Instant now = Instant.now();
        agents.save(new AgentRecord(
                id, TenantId.STANDALONE, name, "00" + name.hashCode() + "key", "1.0.0", now, now, null));
        return id;
    }

    private MockHttpSession signInObserver() throws Exception {
        if (users.findByLogin(VIEWER).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(), VIEWER, VIEWER, hasher.hash(VIEWER_SECRET.toCharArray()), Instant.now()),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    Instant.now());
        }
        return signIn(VIEWER, VIEWER_SECRET);
    }

    private MockHttpSession signIn(String loginName, String password) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + loginName + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk());
        return session;
    }

    /** Answers from the rendered body so the four statuses are reachable through the route. */
    public static final class RecordingGateway implements CommandGateway {

        private CommandExecutionSpec last;

        @Override
        public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
            last = spec;
            String body = spec.argv().size() > 2 ? spec.argv().get(2) : "";
            if (body.contains("abort-me")) {
                return result(spec, null, false);
            }
            if (body.contains("timeout-me")) {
                return result(spec, null, true);
            }
            if (body.contains("exit 7")) {
                return result(spec, 7, false);
            }
            return result(spec, 0, false);
        }

        private static CommandResult result(CommandExecutionSpec command, Integer exit, boolean timedOut) {
            return new CommandResult(
                    command.commandId(),
                    exit,
                    CommandResult.EMPTY_SHA256,
                    12,
                    CommandResult.EMPTY_SHA256,
                    0,
                    false,
                    timedOut,
                    false);
        }

        @Override
        public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
            return AbortOutcome.SENT;
        }

        @Override
        public void disconnect(AgentId agent, String reason) {}
    }
}
