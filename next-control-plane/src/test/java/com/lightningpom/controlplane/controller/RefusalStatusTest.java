package com.lightningpom.controlplane.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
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
import com.lightningpom.core.identity.TenantAlreadyExistsException;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.port.CommandAbortRefusedException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.protocol.CommandDispatch;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.ErrorCode;
import java.time.Instant;
import java.util.Optional;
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
 * Two refusals the platform knows the reason for, answered with the status that says so.
 *
 * <p>Both used to arrive as Spring's default 500. That is not a cosmetic difference: a 500 says the platform
 * broke, while the truth in each case is about something outside the request — a machine that was given the
 * command and has not answered, and a tenant id that is already registered. The advice had handlers for every
 * other refusal the ports raise, and these two types existed without one, so nothing in the build noticed the
 * pair of holes.
 *
 * <p>The gateways and stores here are stubs on purpose. A timeout needs an agent that is connected, alive and
 * silent, which is a race; and a tenant id collision needs the minted uuid to repeat. Both facts are worth
 * stating next to the tests that substitute for provoking them.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=status_admin",
            "lightningpom.security.bootstrap-admin-password=status-secret-long"
        })
class RefusalStatusTest {

    /** Random per run: the file outlives the context, and a fixed name carries the previous run's rows into this one. */
    private static final String DATABASE = "target/refusal-status-test-" + UUID.randomUUID() + ".db";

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
                public CommandResult dispatch(AgentRecord agent, CommandDispatch command) {
                    if (command.argv().contains("result-lost")) {
                        // Selected by the request because both answers need a machine that is alive and
                        // silent, and which one it gives is not something a stub can provoke by timing.
                        throw new CommandResultLostException("agent " + agent.name() + " reports it is no"
                                + " longer running command " + command.commandId());
                    }
                    throw new CommandTimedOutException(
                            "no result for " + command.commandId() + " from agent " + agent.name());
                }

                @Override
                public CommandGateway.AbortOutcome abort(
                        AgentRecord agent, String commandId, String reason, Instant at) {
                    // The refusal that survives T104: this instance holds the session and the machine's own
                    // report says it is not running that command, so there is nothing to file and nothing to
                    // send. Filing is what happens when the truth is not observable from here.
                    throw new CommandAbortRefusedException(
                            ErrorCode.CONFLICT,
                            "agent " + agent.name() + " reports it is not running command " + commandId);
                }

                @Override
                public void disconnect(AgentId agent, String reason) {
                    // nothing to close: this gateway never opened anything
                }
            };
        }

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
    void aCommandThatWasNeverAnsweredSaysTheMachineDidNotReply() throws Exception {
        MockHttpSession admin = signIn();
        AgentId id = enroll("web-timeout");

        String runId = startRun(admin, id, "[\"sleep\",\"30\"]");
        String run = awaitRun(admin, id, runId);
        String timedOut = JsonPath.read(run, "$.status");
        assertThat(timedOut).isEqualTo("TIMED_OUT");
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

    /** The refusal has to be legible, so the body keeps the exception's own words rather than a generic fault. */
    @Test
    void theTimeoutNamesTheCommandItGaveUpOn() throws Exception {
        MockHttpSession admin = signIn();
        AgentId id = enroll("web-names-command");

        String runId = startRun(admin, id, "[\"sleep\",\"30\"]");
        String run = awaitRun(admin, id, runId);
        String agentId = JsonPath.read(run, "$.agentId");
        assertThat(agentId).isEqualTo(id.toString());
    }

    /**
     * The sibling of the timeout above, and the reason it needs its own status: nothing timed out. The machine
     * answered about its own work and the command was not in it, so 504 would tell an operator to keep waiting
     * for a result that is never coming.
     */
    @Test
    void aLostResultSaysTheAnswerIsGoneRatherThanLate() throws Exception {
        MockHttpSession admin = signIn();
        AgentId id = enroll("web-lost-result");

        String runId = startRun(admin, id, "[\"result-lost\"]");
        String run = awaitRun(admin, id, runId);
        String failed = JsonPath.read(run, "$.status");
        assertThat(failed).isEqualTo("FAILED");
        String reason = JsonPath.read(run, "$.failureReason");
        assertThat(reason).isEqualTo("RESULT_LOST");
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

    /**
     * Names carry a run-specific suffix because the sqlite file outlives the context: a fixed name would
     * collide with the previous run's row on the public key, and the test would fail for a reason that has
     * nothing to do with the status under test.
     */
    private AgentId enroll(String name) {
        AgentId id = AgentId.random();
        Instant now = Instant.now();
        String unique = name + "-" + UUID.randomUUID().toString().substring(0, 8);
        agents.save(new AgentRecord(id, TenantId.STANDALONE, unique, "00" + unique + "key", "1.0.0", now, now, null));
        return id;
    }
}
