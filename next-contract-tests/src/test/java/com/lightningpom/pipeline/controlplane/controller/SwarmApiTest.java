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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.asset.controlplane.controller.DockerController;
import com.lightningpom.asset.controlplane.controller.SwarmController;
import com.lightningpom.contract.support.ContractBoundaryAuth;
import com.lightningpom.contract.support.ContractPasswordHasherConfiguration;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmLogTarget;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceSpec;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * The three Swarm read routes end to end, with the session gateway replaced by a stub.
 *
 * <p>What this test owns is the HTTP half: the three list paths reach three different use cases and answer
 * plain arrays, the truncation fact rides in a header, and a machine that is not a Swarm manager is refused
 * with a code that says so rather than as a broken platform. The wire half is the agent's, and the engine
 * mapping is the agent adapter's.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        classes = AssetOperationsApplication.class,
        properties = {
            "lightningpom.security.bootstrap-admin-login=swarm_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret",
            // A web-slice context has no gateway to register stage-exit acknowledgement listeners with.
            "lightningpom.pipeline.gateway-events.enabled=false",
            // Web slice: a fixture hands MockMvc a MockHttpSession; the shared JDBC session store belongs to the
            // cluster gate.
            "spring.autoconfigure.exclude=org.springframework.boot.session.jdbc.autoconfigure.JdbcSessionAutoConfiguration"
        })
@Import({
    ContractPasswordHasherConfiguration.class,
    ContractBoundaryAuth.TestAuth.class,
    SwarmApiTest.StubConfiguration.class
})
public class SwarmApiTest {

    private static final String DATABASE = "target/swarm-api-test-" + UUID.randomUUID() + ".db";
    private static final AgentId AGENT = new AgentId(UUID.randomUUID());
    private static final String ADMIN = "swarm_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final String VIEWER = "swarm_viewer";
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
    private StubSwarmGateway swarm;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @BeforeEach
    void seedMachineAndResetTheStub() {
        swarm.reset();
        Instant now = Instant.now();
        if (agents.findById(TenantId.STANDALONE, AGENT).isEmpty()) {
            agents.save(
                    new AgentRecord(AGENT, TenantId.STANDALONE, "swarm-box", "00".repeat(32), "1.0.0", now, now, null));
        }
        if (users.findByLogin(VIEWER).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(), VIEWER, "Swarm Viewer", hasher.hash(VIEWER_SECRET.toCharArray()), now),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    now);
        }
    }

    /**
     * The body stays the array every client reads; the truncation fact rides in a header. A caller that showed
     * two of ten nodes with no signal would be showing a lie it cannot detect.
     */
    @Test
    void aTruncatedListSaysSoInAHeaderWithoutChangingTheBody() throws Exception {
        MockHttpSession owner = signIn();
        swarm.nodes =
                List.of(new SwarmNodesResult.Node("node-1", "edge-1", "10.0.0.1:2377", "READY", "MANAGER", "ACTIVE"));
        swarm.truncated = true;

        mvc.perform(get("/api/v1/agents/{agentId}/docker/swarm/nodes", AGENT).session(owner))
                .andExpect(status().isOk())
                .andExpect(header().string(SwarmController.TRUNCATED_HEADER, "true"))
                .andExpect(jsonPath("$[0].name").value("edge-1"));
    }

    @Test
    void theThreePathsReachTheThreeListsAndReturnPlainArrays() throws Exception {
        MockHttpSession owner = signIn();
        swarm.nodes =
                List.of(new SwarmNodesResult.Node("node-1", "edge-1", "10.0.0.1:2377", "READY", "MANAGER", "ACTIVE"));
        swarm.services = List.of(new SwarmServicesResult.Service("svc-1", "web", "nginx:1.27", "REPLICATED", 3));
        swarm.tasks = List.of(new SwarmTasksResult.Task("task-1", "web.1", "svc-1", "node-1", "RUNNING", "RUNNING"));

        mvc.perform(get("/api/v1/agents/{agentId}/docker/swarm/nodes", AGENT).session(owner))
                .andExpect(status().isOk())
                .andExpect(header().string(SwarmController.TRUNCATED_HEADER, "false"))
                .andExpect(jsonPath("$[0].name").value("edge-1"))
                .andExpect(jsonPath("$[0].role").value("MANAGER"));
        mvc.perform(get("/api/v1/agents/{agentId}/docker/swarm/services", AGENT).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].image").value("nginx:1.27"))
                .andExpect(jsonPath("$[0].replicas").value(3));
        mvc.perform(get("/api/v1/agents/{agentId}/docker/swarm/tasks", AGENT).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].serviceId").value("svc-1"))
                .andExpect(jsonPath("$[0].desiredState").value("RUNNING"));

        assertEquals(
                List.of("nodes", "services", "tasks"),
                swarm.calls,
                "each path must ask for its own list; a shared dispatcher with three names would pass the bodies"
                        + " and still send the wrong question");
    }

    /**
     * The machine that is not a manager is the case the whole design turns on: the engine's refusal has to
     * arrive as a conflict that says which machine cannot answer, because the operator's next step is to pick
     * the manager and not to retry here.
     */
    @Test
    void aMachineThatIsNotAManagerIsRefusedWithItsOwnCode() throws Exception {
        MockHttpSession owner = signIn();
        swarm.refuse = new DockerRejectedException(
                DockerRejectedException.Reason.SWARM_UNAVAILABLE, "agent swarm-box is not a swarm manager");

        mvc.perform(get("/api/v1/agents/{agentId}/docker/swarm/nodes", AGENT).session(owner))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SWARM_UNAVAILABLE"));
    }

    /** An engine that refused the question is a different fact with a different next step. */
    @Test
    void anEngineThatRefusedTheQuestionIsRefusedWithItsOwnCode() throws Exception {
        MockHttpSession owner = signIn();
        swarm.refuse = new DockerRejectedException(
                DockerRejectedException.Reason.SWARM_REJECTED, "agent swarm-box refused the swarm request");

        mvc.perform(get("/api/v1/agents/{agentId}/docker/swarm/services", AGENT).session(owner))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("SWARM_REJECTED"));
    }

    /**
     * The cluster is the same read of the same machine's runtime as the container list, so the observer is
     * refused here too - and refused before the machine is asked at all.
     */
    @Test
    void anObserverMayNotReadTheCluster() throws Exception {
        MockHttpSession viewer = signIn(VIEWER, VIEWER_SECRET);

        mvc.perform(get("/api/v1/agents/{agentId}/docker/swarm/nodes", AGENT).session(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        assertTrue(swarm.calls.isEmpty(), "the machine must not be asked for a list nobody may read");
    }

    /**
     * A removal carries the echo the server checks: the controller hands it to the use case, which hands it to
     * the agent, which compares it to the engine's name. A caller that skipped the console still has to name
     * the service. An observer may read the list but may not send this.
     */
    @Test
    void removingAServiceCarriesTheConfirmNameAndIsDeniedToAnObserver() throws Exception {
        MockHttpSession owner = signIn();
        mvc.perform(post("/api/v1/agents/{agentId}/docker/swarm/services/{serviceId}/remove", AGENT, "svc-1")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmName\":\"web\"}"))
                .andExpect(status().isNoContent());
        assertEquals(1, swarm.changeCalls);
        assertEquals(SwarmServiceAction.REMOVE, swarm.changeAction);
        assertEquals("svc-1", swarm.changeServiceId);
        assertEquals("web", swarm.changeConfirmName);
        assertEquals(null, swarm.changeImage);

        swarm.reset();
        MockHttpSession viewer = signIn(VIEWER, VIEWER_SECRET);
        mvc.perform(post("/api/v1/agents/{agentId}/docker/swarm/services/{serviceId}/remove", AGENT, "svc-1")
                        .session(viewer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmName\":\"web\"}"))
                .andExpect(status().isForbidden());
        assertEquals(0, swarm.changeCalls, "no change reached the engine for a viewer");
    }

    /** An image update carries the new image and the version it was chosen against; the echo is not part of it. */
    @Test
    void anImageUpdateCarriesItsImageAndVersion() throws Exception {
        MockHttpSession owner = signIn();
        mvc.perform(post("/api/v1/agents/{agentId}/docker/swarm/services/{serviceId}/image", AGENT, "svc-1")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"image\":\"nginx:1.27\",\"version\":7}"))
                .andExpect(status().isNoContent());
        assertEquals(1, swarm.changeCalls);
        assertEquals(SwarmServiceAction.IMAGE_UPDATE, swarm.changeAction);
        assertEquals("nginx:1.27", swarm.changeImage);
        assertEquals(7L, swarm.changeVersion);
        assertEquals(null, swarm.changeConfirmName);
    }

    /**
     * A create sends the whole spec and gets back the id the engine assigned. The spec's field groups reach
     * the gateway unchanged; the observer may read the list but may not create.
     */
    @Test
    void creatingAServiceCarriesTheFullSpecAndIsDeniedToAnObserver() throws Exception {
        MockHttpSession owner = signIn();
        String body = "{\"version\":0,\"spec\":{\"name\":\"web\",\"mode\":\"REPLICATED\",\"replicas\":3,"
                + "\"image\":\"nginx:1.27\",\"hostname\":null,\"args\":[],\"command\":[],"
                + "\"env\":[\"TZ=UTC\"],\"volumes\":[],\"resources\":null,\"endpoint\":null,"
                + "\"update\":null,\"rollback\":null}}";
        mvc.perform(post("/api/v1/agents/{agentId}/docker/swarm/services", AGENT)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value("svc-new"))
                .andExpect(jsonPath("$.created").value(true));
        assertEquals(1, swarm.upsertCalls);
        assertEquals(true, swarm.upsertCreate);
        assertEquals("web", swarm.upsertSpec.name());
        assertEquals(3, swarm.upsertSpec.replicas());
        assertEquals("TZ=UTC", swarm.upsertSpec.env().getFirst());

        swarm.reset();
        MockHttpSession viewer = signIn(VIEWER, VIEWER_SECRET);
        mvc.perform(post("/api/v1/agents/{agentId}/docker/swarm/services", AGENT)
                        .session(viewer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());
        assertEquals(0, swarm.upsertCalls, "no spec reached the engine for a viewer");
    }

    /** A rewrite carries the version it was read at; the engine is the one that checks it is still current. */
    @Test
    void updatingAServiceCarriesItsVersion() throws Exception {
        MockHttpSession owner = signIn();
        String body = "{\"version\":7,\"spec\":{\"name\":\"web\",\"mode\":\"REPLICATED\",\"replicas\":3,"
                + "\"image\":\"nginx:1.28\",\"hostname\":null,\"args\":[],\"command\":[],"
                + "\"env\":[],\"volumes\":[],\"resources\":null,\"endpoint\":null,"
                + "\"update\":null,\"rollback\":null}}";
        mvc.perform(MockMvcRequestBuilders.put(
                                "/api/v1/agents/{agentId}/docker/swarm/services/{serviceId}", AGENT, "svc-1")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("svc-1"))
                .andExpect(jsonPath("$.created").value(false));
        assertEquals(1, swarm.upsertCalls);
        assertEquals(false, swarm.upsertCreate);
        assertEquals("svc-1", swarm.upsertServiceId);
        assertEquals(7L, swarm.upsertVersion);
        assertEquals("nginx:1.28", swarm.upsertSpec.image());
    }

    /**
     * Initialising a cluster is the destructive half of Swarm: the owner-only action, an explicit
     * acknowledgement, and the two optional engine hints. An observer is refused before the machine is asked.
     */
    @Test
    void initialisingAClusterRequiresTheOwnerAndTheExplicitAcknowledgement() throws Exception {
        MockHttpSession owner = signIn();
        mvc.perform(post("/api/v1/agents/{agentId}/docker/swarm/init", AGENT)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmInit\":true,\"listenAddr\":\"10.0.0.1:2377\",\"force\":false}"))
                .andExpect(status().isNoContent());
        assertEquals(1, swarm.clusterCalls);
        assertEquals(SwarmServiceAction.INIT, swarm.clusterAction);
        assertEquals(true, swarm.clusterArgs.confirmInit());
        assertEquals("10.0.0.1:2377", swarm.clusterArgs.listenAddr());

        swarm.reset();
        mvc.perform(post("/api/v1/agents/{agentId}/docker/swarm/init", AGENT)
                        .session(signIn(VIEWER, VIEWER_SECRET))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmInit\":true}"))
                .andExpect(status().isForbidden());
        assertEquals(0, swarm.clusterCalls, "no cluster lifecycle request reached the machine for a viewer");
    }

    /** A frame without the acknowledgement is refused at the edge, before any machine is asked. */
    @Test
    void anInitWithoutItsAcknowledgementIsRefusedBeforeTheMachine() throws Exception {
        mvc.perform(post("/api/v1/agents/{agentId}/docker/swarm/init", AGENT)
                        .session(signIn())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmInit\":false}"))
                .andExpect(status().isBadRequest());
        assertEquals(0, swarm.clusterCalls);
    }

    /** Joining carries the manager addresses and the token; the token is a credential, not chain content. */
    @Test
    void joiningCarriesTheAddressesAndTheToken() throws Exception {
        mvc.perform(post("/api/v1/agents/{agentId}/docker/swarm/join", AGENT)
                        .session(signIn())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmJoin\":true,\"remoteAddrs\":[\"10.0.0.2:2377\"],"
                                + "\"joinToken\":\"SWMTKN-1-abc\"}"))
                .andExpect(status().isNoContent());
        assertEquals(SwarmServiceAction.JOIN, swarm.clusterAction);
        assertEquals(List.of("10.0.0.2:2377"), swarm.clusterArgs.remoteAddrs());
        assertEquals("SWMTKN-1-abc", swarm.clusterArgs.joinToken());
    }

    /** Leaving carries the engine's swarm-id echo and an explicit force flag. */
    @Test
    void leavingCarriesTheSwarmIdEchoAndTheExplicitForce() throws Exception {
        mvc.perform(post("/api/v1/agents/{agentId}/docker/swarm/leave", AGENT)
                        .session(signIn())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmSwarmId\":\"swarm-1\",\"force\":true}"))
                .andExpect(status().isNoContent());
        assertEquals(SwarmServiceAction.LEAVE, swarm.clusterAction);
        assertEquals("swarm-1", swarm.clusterArgs.confirmSwarmId());
        assertEquals(true, swarm.clusterArgs.force());
    }

    /** Removing a node needs the operator's echo of the node id it names in the path. */
    @Test
    void removingANodeCarriesTheConfirmNodeId() throws Exception {
        mvc.perform(post("/api/v1/agents/{agentId}/docker/swarm/nodes/{nodeId}/remove", AGENT, "node-1")
                        .session(signIn())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmNodeId\":\"node-1\"}"))
                .andExpect(status().isNoContent());
        assertEquals(SwarmServiceAction.REMOVE_NODE, swarm.clusterAction);
        assertEquals("node-1", swarm.clusterArgs.nodeId());
        assertEquals("node-1", swarm.clusterArgs.confirmNodeId());
    }

    /** A node update names availability and role; the wire record refuses an empty change. */
    @Test
    void updatingANodeCarriesItsAvailabilityAndRole() throws Exception {
        mvc.perform(MockMvcRequestBuilders.put("/api/v1/agents/{agentId}/docker/swarm/nodes/{nodeId}", AGENT, "node-1")
                        .session(signIn())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"availability\":\"DRAIN\"}"))
                .andExpect(status().isNoContent());
        assertEquals(SwarmServiceAction.UPDATE_NODE, swarm.clusterAction);
        assertEquals("node-1", swarm.clusterArgs.nodeId());
        assertEquals("DRAIN", swarm.clusterArgs.availability());
        assertEquals(null, swarm.clusterArgs.role());
    }

    /**
     * A service log snapshot is the same NDJSON shape as the container log route, and the target it names is the
     * service, not a container: the whole point of the frame group is that the manager resolves the fan-out.
     */
    @Test
    void aServiceLogSnapshotArrivesAsNdjsonAndClosesItsHandle() throws Exception {
        MockHttpSession owner = signIn();
        swarm.logChunks = List.of("first line\n", "second line");
        swarm.logCloseReason = DockerLogCloseReason.COMPLETED;

        MvcResult started = mvc.perform(
                        get("/api/v1/agents/{agentId}/docker/swarm/services/{serviceId}/logs", AGENT, "svc-1")
                                .session(owner)
                                .param("tail", "5")
                                .param("follow", "true"))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();

        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> swarm.logClosed);
        mvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().contentTypeCompatibleWith(DockerController.LOGS_MEDIA_TYPE))
                .andExpect(content()
                        .string("{\"text\":\"first line\\n\"}\n"
                                + "{\"text\":\"second line\"}\n"
                                + "{\"closed\":\"COMPLETED\"}\n"));

        assertEquals("SERVICE", swarm.logTarget);
        assertEquals("svc-1", swarm.logTargetId);
        assertEquals(5, swarm.logTail);
        assertTrue(swarm.logFollow);
        assertTrue(swarm.logClosed, "a finished response must close the machine's stream handle");
    }

    /** The task route names a task target; a task is one replica's output, not the service's. */
    @Test
    void theTaskRouteNamesTheTaskTarget() throws Exception {
        MockHttpSession owner = signIn();
        swarm.logCloseReason = DockerLogCloseReason.COMPLETED;

        MvcResult started = mvc.perform(
                        get("/api/v1/agents/{agentId}/docker/swarm/tasks/{taskId}/logs", AGENT, "task-1")
                                .session(owner))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();

        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> swarm.logClosed);
        mvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"closed\":\"COMPLETED\"}\n"));

        assertEquals("TASK", swarm.logTarget);
        assertEquals("task-1", swarm.logTargetId);
        assertEquals(200, swarm.logTail, "the documented default tail");
        assertFalse(swarm.logFollow, "the documented default is a snapshot");
    }

    /** Reading a workload's output is READ_DOCKER, not a write; the observer still may not read it. */
    @Test
    void anObserverMayNotReadSwarmLogs() throws Exception {
        mvc.perform(get("/api/v1/agents/{agentId}/docker/swarm/services/{serviceId}/logs", AGENT, "svc-1")
                        .session(signIn(VIEWER, VIEWER_SECRET)))
                .andExpect(status().isForbidden());
        assertEquals(null, swarm.logTarget, "the machine must not be asked for a stream nobody may read");
    }

    private MockHttpSession signIn() throws Exception {
        return signIn(ADMIN, ADMIN_SECRET);
    }

    private MockHttpSession signIn(String loginName, String password) throws Exception {
        return ContractBoundaryAuth.sessionFor(loginName);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class StubConfiguration {

        @Bean
        @Primary
        StubSwarmGateway stubSwarmGateway() {
            return new StubSwarmGateway();
        }
    }

    /** A gateway that answers from settable fields and records which list was asked for. */
    public static final class StubSwarmGateway implements DockerSwarmGateway {

        public volatile List<SwarmNodesResult.Node> nodes = List.of();
        public volatile List<SwarmServicesResult.Service> services = List.of();
        public volatile List<SwarmTasksResult.Task> tasks = List.of();
        volatile boolean truncated;
        volatile RuntimeException refuse;
        final List<String> calls = new ArrayList<>();
        volatile SwarmServiceAction changeAction;
        volatile String changeServiceId;
        volatile String changeConfirmName;
        volatile String changeImage;
        volatile long changeVersion;
        public int changeCalls;
        volatile SwarmServiceAction clusterAction;
        volatile SwarmClusterActionArgs clusterArgs;
        public int clusterCalls;
        volatile List<String> logChunks = List.of();
        public volatile DockerLogCloseReason logCloseReason;
        volatile String logFailure;
        volatile String logTarget;
        volatile String logTargetId;
        volatile int logTail;
        volatile boolean logFollow;
        volatile boolean logClosed;

        public void reset() {
            nodes = List.of();
            services = List.of();
            tasks = List.of();
            truncated = false;
            refuse = null;
            calls.clear();
            changeAction = null;
            changeServiceId = null;
            changeConfirmName = null;
            changeImage = null;
            changeVersion = -1;
            changeCalls = 0;
            clusterAction = null;
            clusterArgs = null;
            clusterCalls = 0;
            logChunks = List.of();
            logCloseReason = null;
            logFailure = null;
            logTarget = null;
            logTargetId = null;
            logTail = 0;
            logFollow = false;
            logClosed = false;
            upsertCalls = 0;
            upsertCreate = false;
            upsertServiceId = null;
            upsertSpec = null;
            upsertVersion = -1;
        }

        @Override
        public DockerListing<SwarmNodesResult.Node> nodes(AgentRecord agent) {
            calls.add("nodes");
            failIfAsked();
            return new DockerListing<>(nodes, truncated);
        }

        @Override
        public DockerListing<SwarmServicesResult.Service> services(AgentRecord agent) {
            calls.add("services");
            failIfAsked();
            return new DockerListing<>(services, truncated);
        }

        @Override
        public DockerListing<SwarmTasksResult.Task> tasks(AgentRecord agent) {
            calls.add("tasks");
            failIfAsked();
            return new DockerListing<>(tasks, truncated);
        }

        @Override
        public void changeService(
                AgentRecord agent,
                SwarmServiceAction action,
                String serviceId,
                String confirmName,
                String image,
                long version) {
            failIfAsked();
            changeCalls++;
            changeAction = action;
            changeServiceId = serviceId;
            changeConfirmName = confirmName;
            changeImage = image;
            changeVersion = version;
        }

        volatile int upsertCalls;
        volatile boolean upsertCreate;
        volatile String upsertServiceId;
        volatile SwarmServiceSpec upsertSpec;
        volatile long upsertVersion;

        @Override
        public DockerLogStream openLogs(
                AgentRecord agent,
                SwarmLogTarget target,
                String targetId,
                int tail,
                boolean follow,
                DockerLogListener listener) {
            failIfAsked();
            logTarget = target.name();
            logTargetId = targetId;
            logTail = tail;
            logFollow = follow;
            for (String chunk : logChunks) {
                listener.chunk(chunk);
            }
            if (logCloseReason != null) {
                listener.closed(logCloseReason);
            }
            if (logFailure != null) {
                listener.failed(logFailure);
            }
            return new DockerLogStream() {
                @Override
                public void close() {
                    logClosed = true;
                }
            };
        }

        @Override
        public void changeCluster(AgentRecord agent, SwarmServiceAction action, SwarmClusterActionArgs args) {
            failIfAsked();
            clusterCalls++;
            clusterAction = action;
            clusterArgs = args;
        }

        @Override
        public String upsertService(AgentRecord agent, SwarmServiceSpec spec, String serviceId, long version) {
            failIfAsked();
            upsertCalls++;
            upsertCreate = serviceId == null;
            upsertServiceId = serviceId;
            upsertSpec = spec;
            upsertVersion = version;
            return serviceId == null ? "svc-new" : serviceId;
        }

        private void failIfAsked() {
            if (refuse != null) {
                throw refuse;
            }
        }
    }
}
