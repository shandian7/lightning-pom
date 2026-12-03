package com.lightningpom.controlplane.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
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
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Script triggers over HTTP (M15-4): the management routes behind a session, and the public door behind a
 * bearer token and nothing else.
 *
 * <p>The public call is sent with no session and no CSRF token on purpose - that is the request a CI job makes,
 * and the point of this slice is that the chain accepts it while every other write still refuses one. The
 * gateway is a recording stub, so the assertion can see the argv the machine would receive.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=trigger_admin",
            "lightningpom.security.bootstrap-admin-password=trigger-secret-long"
        })
class ScriptTriggerApiTest {

    private static final String DATABASE = "target/script-trigger-api-test-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "trigger_admin";
    private static final String ADMIN_SECRET = "trigger-secret-long";
    private static final String VIEWER = "trigger_viewer";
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

    @TestConfiguration
    static class Gateway {

        @Bean
        @Primary
        RecordingGateway recordingGateway() {
            return new RecordingGateway();
        }
    }

    @Test
    void anOwnerMintsATriggerAndTheTokenIsShownOnce() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("trigger-mint");
        String script = createScript(owner, "echo ${env}");

        MvcResult created = mvc.perform(post("/api/v1/scripts/" + script + "/triggers")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"ci\",\"agentId\":\"" + agent + "\",\"variables\":{\"env\":\"prod\"},"
                                + "\"minIntervalSeconds\":60}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.token").isString())
                .andExpect(jsonPath("$.trigger.tokenPrefix").isString())
                .andExpect(jsonPath("$.trigger.agentId").value(agent.toString()))
                .andExpect(jsonPath("$.trigger.variables").value(1))
                .andExpect(jsonPath("$.trigger.state").value("ACTIVE"))
                .andReturn();
        String token = JsonPath.read(created.getResponse().getContentAsString(), "$.token");
        String prefix = JsonPath.read(created.getResponse().getContentAsString(), "$.trigger.tokenPrefix");
        assertThat(token).startsWith(prefix);

        MvcResult list = mvc.perform(
                        get("/api/v1/scripts/" + script + "/triggers").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].tokenPrefix").value(prefix))
                .andReturn();
        assertThat(list.getResponse().getContentAsString())
                .doesNotContain(token)
                .as("the list carries the prefix, never the value the prefix belongs to");
    }

    @Test
    void thePublicDoorRunsTheScriptWithNoSessionAndNoCsrfToken() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("trigger-run");
        String script = createScript(owner, "printf '%s\\n' ${env}");
        String token = mint(owner, script, agent, "run", 60);

        MvcResult started = mvc.perform(post("/api/v1/script-triggers/run")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.scriptId").value(script))
                .andExpect(jsonPath("$.agentId").value(agent.toString()))
                .andExpect(jsonPath("$.runId").isString())
                .andReturn();
        String runId = JsonPath.read(started.getResponse().getContentAsString(), "$.runId");

        String run = awaitRun(owner, script, runId);
        assertThat((String) JsonPath.read(run, "$.status")).isEqualTo("SUCCEEDED");
        assertThat(gateway.last.argv()).containsExactly("sh", "-c", "printf '%s\\n' 'prod'");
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
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("trigger-revoked");
        String script = createScript(owner, "echo closed");
        String token = mint(owner, script, agent, "closed", 60);
        String triggerId = triggerId(owner, script);

        mvc.perform(delete("/api/v1/scripts/" + script + "/triggers/" + triggerId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revoked").value(true));

        mvc.perform(post("/api/v1/script-triggers/run")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SCRIPT_TRIGGER_REJECTED"));
    }

    @Test
    void theRowsOwnIntervalAnswersWithAThrottle() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("trigger-throttle");
        String script = createScript(owner, "echo once");
        String token = mint(owner, script, agent, "throttle", 3600);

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
    void anObserverCannotMintOrListTheDoors() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        MockHttpSession observer = signInObserver();
        AgentId agent = enrollAgent("trigger-observer");
        String script = createScript(owner, "echo hi");

        mvc.perform(post("/api/v1/scripts/" + script + "/triggers")
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"ci\",\"agentId\":\"" + agent + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/scripts/" + script + "/triggers").session(observer))
                .andExpect(status().isForbidden());
    }

    private String mint(MockHttpSession session, String script, AgentId agent, String name, int interval)
            throws Exception {
        MvcResult created = mvc.perform(post("/api/v1/scripts/" + script + "/triggers")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"agentId\":\"" + agent + "\","
                                + "\"variables\":{\"env\":\"prod\"},\"minIntervalSeconds\":" + interval + "}"))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(created.getResponse().getContentAsString(), "$.token");
    }

    private String triggerId(MockHttpSession session, String script) throws Exception {
        MvcResult list = mvc.perform(
                        get("/api/v1/scripts/" + script + "/triggers").session(session))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(list.getResponse().getContentAsString(), "$.records[0].id");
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

    private String awaitRun(MockHttpSession session, String script, String runId) throws Exception {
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

    /** Always succeeds; the assertions are about the argv and the door, not about exit-code branching. */
    static final class RecordingGateway implements CommandGateway {

        private CommandExecutionSpec last;

        @Override
        public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
            last = spec;
            return new CommandResult(
                    spec.commandId(),
                    0,
                    CommandResult.EMPTY_SHA256,
                    12,
                    CommandResult.EMPTY_SHA256,
                    0,
                    false,
                    false,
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
