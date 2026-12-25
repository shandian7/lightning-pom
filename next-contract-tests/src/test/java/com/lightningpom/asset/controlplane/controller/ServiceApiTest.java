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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.asset.core.usecase.RecordServiceRuntimeUseCase;
import com.lightningpom.contract.support.ContractBoundaryAuth;
import com.lightningpom.contract.support.ContractPasswordHasherConfiguration;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.service.ServiceLogTail;
import com.lightningpom.core.service.ServiceRejectedException;
import com.lightningpom.protocol.ServiceAction;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceRuntimeReport;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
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
 * The constant-service HTTP surface: the eight routes, the offline-tolerant definition write, the
 * live-machine requirement for actions, the name-echoed delete, and the runtime mirror folded into the read views.
 *
 * <p>The gateway is a recording stub because a successful action needs a machine that answers; the point here is
 * the HTTP surface and its refusals, not the socket (which its own test covers).
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=service_admin",
            "lightningpom.security.bootstrap-admin-password=service-secret-long",
            // Web slice: a fixture hands MockMvc a MockHttpSession; the shared JDBC session store belongs to the
            // cluster gate.
            "spring.autoconfigure.exclude=org.springframework.boot.session.jdbc.autoconfigure.JdbcSessionAutoConfiguration"
        })
@Import({ContractPasswordHasherConfiguration.class, ContractBoundaryAuth.TestAuth.class})
public class ServiceApiTest {

    private static final String DATABASE = "target/service-api-test-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "service_admin";
    private static final String ADMIN_SECRET = "service-secret-long";
    private static final String VIEWER = "service_viewer";
    private static final String VIEWER_SECRET = "service-viewer-secret-long";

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
    private RecordServiceRuntimeUseCase recordRuntime;

    @Autowired
    private RecordingServiceGateway gateway;

    @BeforeEach
    void resetGateway() {
        gateway.definitions.clear();
        gateway.actions.clear();
        gateway.offline = false;
        gateway.refuse = false;
        gateway.cleared = 0;
        gateway.lastTailLines = 0;
    }

    @TestConfiguration
    static class Gateway {

        @Bean
        @Primary
        RecordingServiceGateway recordingServiceGateway() {
            return new RecordingServiceGateway();
        }
    }

    @Test
    void anOwnerCreatesEditsReadsAndForgetsAService() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("service-box");

        String name = "web-" + UUID.randomUUID();
        String id = create(owner, agent, name, "JAR");
        mvc.perform(get("/api/v1/services").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records").isArray());
        assertThat(names(owner)).contains(name);
        mvc.perform(get("/api/v1/services/" + id).session(owner))
                .andExpect(jsonPath("$.hasEnvironment").value(true))
                .andExpect(jsonPath("$.runtime").value((Object) null));

        mvc.perform(get("/api/v1/services/" + id).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runMode").value("JAR"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.logMaxBytes").value(10_485_760))
                .andExpect(jsonPath("$.logKeepFiles").value(5));

        String renamed = name + "-2";
        mvc.perform(put("/api/v1/services/" + id)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(fileBody(agent, renamed, "run.sh")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(renamed))
                .andExpect(jsonPath("$.runMode").value("FILE"))
                .andExpect(jsonPath("$.version").value(2));

        mvc.perform(post("/api/v1/services/" + id + "/start").session(owner).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/v1/services/" + id + "/restart").session(owner).with(csrf()))
                .andExpect(status().isNoContent());
        assertThat(gateway.actions).containsExactly(ServiceAction.START, ServiceAction.RESTART);

        mvc.perform(delete("/api/v1/services/" + id).session(owner).with(csrf()))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/api/v1/services/" + id).session(owner).with(csrf()).param("confirmName", "wrong"))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/api/v1/services/" + id).session(owner).with(csrf()).param("confirmName", renamed))
                .andExpect(status().isNoContent());
        assertThat(names(owner)).doesNotContain(renamed);
    }

    @Test
    void anOfflineAgentStillKeepsTheDefinitionButAnActionSaysUnreachable() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("service-offline-box");
        gateway.offline = true;

        String name = "offline-" + UUID.randomUUID();
        String id = create(owner, agent, name, "JAR");
        mvc.perform(get("/api/v1/services/" + id).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(name));

        mvc.perform(post("/api/v1/services/" + id + "/start").session(owner).with(csrf()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AGENT_UNREACHABLE"));
        mvc.perform(post("/api/v1/services/" + id + "/stop").session(owner).with(csrf()))
                .andExpect(status().isServiceUnavailable());
        mvc.perform(post("/api/v1/services/" + id + "/restart").session(owner).with(csrf()))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void anAgentsExplicitRefusalAnswersConflict() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("service-refusing-box");
        gateway.refuse = true;

        mvc.perform(post("/api/v1/services")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jarBody(agent, "refused")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SERVICE_REJECTED"));
    }

    @Test
    void oneNamePerAgentIsANameClash() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("service-clash-box");

        String name = "clash-" + UUID.randomUUID();
        create(owner, agent, name, "JAR");

        mvc.perform(post("/api/v1/services")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jarBody(agent, name)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAME_TAKEN"));
    }

    @Test
    void anObserverReadsTheRowsButCannotWriteOrAct() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("service-observer-box");
        String name = "observed-" + UUID.randomUUID();
        String id = create(owner, agent, name, "JAR");
        MockHttpSession observer = signInObserver();

        mvc.perform(get("/api/v1/services").session(observer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records").isArray());
        mvc.perform(get("/api/v1/services/" + id).session(observer)).andExpect(status().isOk());

        mvc.perform(post("/api/v1/services")
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jarBody(agent, "by-observer-" + UUID.randomUUID())))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/services/" + id + "/start").session(observer).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/services/" + id)
                        .session(observer)
                        .with(csrf())
                        .param("confirmName", name))
                .andExpect(status().isForbidden());
    }

    @Test
    void aMalformedDefinitionIsRefusedBeforeAnyWrite() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("service-malformed-box");
        String jarName = "jar-" + UUID.randomUUID();
        String scriptName = "script-" + UUID.randomUUID();
        String modeName = "mode-" + UUID.randomUUID();

        mvc.perform(post("/api/v1/services")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"" + agent + "\",\"name\":\"" + jarName + "\","
                                + "\"runMode\":\"JAR\",\"workingDirectory\":\"/srv\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/services")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"" + agent + "\",\"name\":\"" + scriptName + "\","
                                + "\"runMode\":\"SCRIPT\",\"scriptId\":\"" + UUID.randomUUID() + "\","
                                + "\"workingDirectory\":\"/srv\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/services")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"" + agent + "\",\"name\":\"" + modeName + "\","
                                + "\"runMode\":\"CARRIER\",\"workingDirectory\":\"/srv\"}"))
                .andExpect(status().isBadRequest());
        assertThat(names(owner)).doesNotContain(jarName, scriptName, modeName);
    }

    @Test
    void aTailIsReadableAndAClearNeedsTheNameEchoed() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("service-log-box");
        String name = "logs-" + UUID.randomUUID();
        String id = create(owner, agent, name, "JAR");
        gateway.tailText = "line one\nline two";
        gateway.tailTruncated = true;
        gateway.tailLineCount = 2;

        mvc.perform(get("/api/v1/services/" + id + "/logs").session(owner).param("tail", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.text").value("line one\nline two"))
                .andExpect(jsonPath("$.truncated").value(true))
                .andExpect(jsonPath("$.lines").value(2));
        assertThat(gateway.lastTailLines).isEqualTo(20);

        mvc.perform(get("/api/v1/services/" + id + "/logs").session(owner).param("tail", "0"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/services/" + id + "/logs").session(owner).param("tail", "2001"))
                .andExpect(status().isBadRequest());

        mvc.perform(delete("/api/v1/services/" + id + "/logs").session(owner).with(csrf()))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/api/v1/services/" + id + "/logs")
                        .session(owner)
                        .with(csrf())
                        .param("confirmName", "wrong"))
                .andExpect(status().isBadRequest());
        gateway.cleared = 2;
        mvc.perform(delete("/api/v1/services/" + id + "/logs")
                        .session(owner)
                        .with(csrf())
                        .param("confirmName", name))
                .andExpect(status().isNoContent());

        MockHttpSession observer = signInObserver();
        mvc.perform(get("/api/v1/services/" + id + "/logs").session(observer)).andExpect(status().isOk());
        mvc.perform(delete("/api/v1/services/" + id + "/logs")
                        .session(observer)
                        .with(csrf())
                        .param("confirmName", name))
                .andExpect(status().isForbidden());

        gateway.offline = true;
        mvc.perform(get("/api/v1/services/" + id + "/logs").session(owner))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AGENT_UNREACHABLE"));
    }

    @Test
    void aRuntimeReportAppearsOnTheReadFace() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enrollAgent("service-runtime-box");
        String id = create(owner, agent, "runtime-" + UUID.randomUUID(), "JAR");

        recordRuntime.record(
                TenantId.STANDALONE,
                new ServiceRuntimeReport(
                        id,
                        agent.toString(),
                        ServiceDesiredState.RUNNING,
                        ServiceActualState.FAILED,
                        null,
                        137,
                        5,
                        List.of(1_700_000_000_000L),
                        "process exited 137",
                        Instant.now().toEpochMilli(),
                        1));

        mvc.perform(get("/api/v1/services/" + id).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runtime.actualState").value("FAILED"))
                .andExpect(jsonPath("$.runtime.restartCount").value(5))
                .andExpect(jsonPath("$.runtime.lastError").value("process exited 137"));
    }

    private List<String> names(MockHttpSession session) throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/services").session(session))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.records[*].name");
    }

    private String create(MockHttpSession owner, AgentId agent, String name, String mode) throws Exception {
        MvcResult created = mvc.perform(post("/api/v1/services")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jarBody(agent, name)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.runMode").value(mode))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.hasEnvironment").value(true))
                .andExpect(jsonPath("$.probeKind").value("HTTP"))
                .andExpect(jsonPath("$.probePort").value(8080))
                .andExpect(jsonPath("$.probePath").value("/health"))
                .andExpect(jsonPath("$.probeIntervalSeconds").value(10))
                .andExpect(jsonPath("$.probeFailureThreshold").value(2))
                .andReturn();
        return JsonPath.read(created.getResponse().getContentAsString(), "$.id");
    }

    private static String jarBody(AgentId agent, String name) {
        return "{\"agentId\":\"" + agent + "\",\"name\":\"" + name + "\",\"runMode\":\"JAR\","
                + "\"mainClass\":\"com.acme.Main\",\"jvmArgs\":\"-Xmx128m\",\"args\":\"--port 8080\","
                + "\"workingDirectory\":\"/srv/app\",\"environment\":{\"SPRING_PROFILES_ACTIVE\":\"prod\"},"
                + "\"restartPolicy\":\"ON_FAILURE\",\"autoStart\":false,"
                + "\"probeKind\":\"HTTP\",\"probePort\":8080,\"probePath\":\"/health\","
                + "\"probeIntervalSeconds\":10,\"probeFailureThreshold\":2}";
    }

    private static String fileBody(AgentId agent, String name, String command) {
        return "{\"agentId\":\"" + agent + "\",\"name\":\"" + name + "\",\"runMode\":\"FILE\","
                + "\"command\":\"" + command + "\",\"workingDirectory\":\"/srv/app\","
                + "\"restartPolicy\":\"ALWAYS\",\"autoStart\":true,"
                + "\"logMaxBytes\":4194304,\"logKeepFiles\":3}";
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
        return ContractBoundaryAuth.sessionFor(loginName);
    }

    /** Records what a definition write delivered and what an action asked for; can simulate an offline machine. */
    public static final class RecordingServiceGateway implements ServiceGateway {

        final List<ServiceDefinitionPayload> definitions = new CopyOnWriteArrayList<>();
        final List<ServiceAction> actions = new CopyOnWriteArrayList<>();
        volatile boolean offline;
        volatile boolean refuse;
        volatile String tailText = "";
        volatile boolean tailTruncated;
        volatile int tailLineCount;
        volatile int cleared;
        volatile int lastTailLines;

        @Override
        public void deliverDefinition(AgentRecord agent, ServiceDefinitionPayload payload) {
            if (offline) {
                throw new AgentUnreachableException("offline");
            }
            if (refuse) {
                throw new ServiceRejectedException("STALE_VERSION");
            }
            definitions.add(payload);
        }

        @Override
        public void deleteDefinition(AgentRecord agent, String serviceId, long version) {
            if (offline) {
                throw new AgentUnreachableException("offline");
            }
        }

        @Override
        public void control(AgentRecord agent, String serviceId, ServiceAction action) {
            if (offline) {
                throw new AgentUnreachableException("offline");
            }
            actions.add(action);
        }

        @Override
        public ServiceLogTail tailLogs(AgentRecord agent, String serviceId, int tailLines) {
            lastTailLines = tailLines;
            if (offline) {
                throw new AgentUnreachableException("offline");
            }
            return new ServiceLogTail(tailText, tailTruncated, tailLineCount);
        }

        @Override
        public int clearLogs(AgentRecord agent, String serviceId) {
            if (offline) {
                throw new AgentUnreachableException("offline");
            }
            return cleared;
        }
    }
}
