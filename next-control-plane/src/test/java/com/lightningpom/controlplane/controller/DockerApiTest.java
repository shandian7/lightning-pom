package com.lightningpom.controlplane.controller;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerExecStream;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerVolumesResult;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The four Docker read routes end to end, with the session gateway replaced by a stub.
 *
 * <p>What this test owns is the HTTP half: the four list paths reach four different use cases and answer plain
 * arrays, the log path streams NDJSON and closes its handle when the answer ends, and a machine that never
 * advertised Docker is refused as a conflict the operator can act on rather than as a broken platform. The
 * wire half is {@code AgentDockerWireTest}'s job, and the adapter's is {@code LocalDockerDaemonTest}'s.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=docker_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret"
        })
class DockerApiTest {

    // The suffix is generated at load, not fixed in the source: a file left behind by an earlier run of this
    // suite (the value used to be compile-time constant) carried state into the next one and made cancel lose
    // its handle intermittently when the whole reactor ran. Each run starts from nothing.
    private static final String DATABASE =
            "target/docker-api-test-" + UUID.randomUUID() + "-" + System.nanoTime() + ".db";
    private static final AgentId AGENT = new AgentId(UUID.randomUUID());
    private static final AgentId OTHER_AGENT = new AgentId(UUID.randomUUID());
    private static final String ADMIN = "docker_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final String VIEWER = "docker_viewer";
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
    private StubGateway docker;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @BeforeEach
    void seedMachineAndResetTheStub() {
        docker.reset();
        Instant now = Instant.now();
        if (agents.findById(TenantId.STANDALONE, AGENT).isEmpty()) {
            agents.save(new AgentRecord(
                    AGENT, TenantId.STANDALONE, "docker-box", "00".repeat(32), "1.0.0", now, now, null));
        }
        if (agents.findById(TenantId.STANDALONE, OTHER_AGENT).isEmpty()) {
            agents.save(new AgentRecord(
                    OTHER_AGENT, TenantId.STANDALONE, "docker-other", "11".repeat(32), "1.0.0", now, now, null));
        }
        if (users.findByLogin(VIEWER).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(), VIEWER, "Docker Viewer", hasher.hash(VIEWER_SECRET.toCharArray()), now),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    now);
        }
    }

    /**
     * The body stays the array every client reads; the truncation fact rides in a header. A caller that showed
     * 500 of 1,500 containers with no signal would be showing a lie it cannot detect.
     */
    @Test
    void aTruncatedListSaysSoInAHeaderWithoutChangingTheBody() throws Exception {
        MockHttpSession owner = signIn();
        docker.containers = List.of(new DockerContainersResult.Container("c1", "web", "nginx:1.27", "running", "Up"));
        docker.truncated = true;

        mvc.perform(get("/api/v1/agents/{agentId}/docker/containers", AGENT).session(owner))
                .andExpect(status().isOk())
                .andExpect(header().string(DockerController.TRUNCATED_HEADER, "true"))
                .andExpect(jsonPath("$[0].name").value("web"));
        docker.truncated = false;
        mvc.perform(get("/api/v1/agents/{agentId}/docker/images", AGENT).session(owner))
                .andExpect(status().isOk())
                .andExpect(header().string(DockerController.TRUNCATED_HEADER, "false"));
    }

    @Test
    void theFourPathsReachTheFourListsAndReturnPlainArrays() throws Exception {
        MockHttpSession owner = signIn();
        docker.containers = List.of(new DockerContainersResult.Container("c1", "web", "nginx:1.27", "running", "Up"));
        docker.images = List.of(new DockerImagesResult.Image("i1", List.of("nginx:1.27"), 10L, 20L));
        docker.networks = List.of(new DockerNetworksResult.Network("n1", "bridge", "bridge", "local"));
        docker.volumes = List.of(new DockerVolumesResult.Volume("data", "local", "/var/lib/docker/volumes/data"));

        mvc.perform(get("/api/v1/agents/{agentId}/docker/containers", AGENT).session(owner))
                .andExpect(status().isOk())
                .andExpect(header().string(DockerController.TRUNCATED_HEADER, "false"))
                .andExpect(jsonPath("$[0].name").value("web"))
                .andExpect(jsonPath("$[0].image").value("nginx:1.27"));
        mvc.perform(get("/api/v1/agents/{agentId}/docker/images", AGENT).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].repoTags[0]").value("nginx:1.27"));
        mvc.perform(get("/api/v1/agents/{agentId}/docker/networks", AGENT).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].driver").value("bridge"));
        mvc.perform(get("/api/v1/agents/{agentId}/docker/volumes", AGENT).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].mountpoint").value("/var/lib/docker/volumes/data"));

        Assertions.assertEquals(
                List.of("containers", "images", "networks", "volumes"),
                docker.calls,
                "each path must ask for its own list; a shared dispatcher with four names would pass the bodies"
                        + " and still send the wrong question");
    }

    /**
     * The stream's whole shape in one reading: each chunk is its own JSON object, the terminal is the last
     * object, and the response is not an array a client has to complete before it can show the first line.
     * The same reading proves the handle was closed once the response finished - a followed stream that
     * forgets to close keeps asking the machine for lines nobody reads.
     */
    @Test
    void aLogSnapshotArrivesAsNdjsonAndEndsWithItsCloseReason() throws Exception {
        MockHttpSession owner = signIn();
        docker.logChunks = List.of("first line\n", "second line");
        docker.logCloseReason = DockerLogCloseReason.COMPLETED;

        MvcResult started = mvc.perform(
                        get("/api/v1/agents/{agentId}/docker/containers/{containerId}/logs", AGENT, "c1")
                                .session(owner)
                                .param("tail", "5")
                                .param("follow", "true"))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();

        await().atMost(Duration.ofSeconds(5)).until(() -> docker.logClosed);
        mvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().contentTypeCompatibleWith(DockerController.LOGS_MEDIA_TYPE))
                .andExpect(content()
                        .string("{\"text\":\"first line\\n\"}\n"
                                + "{\"text\":\"second line\"}\n"
                                + "{\"closed\":\"COMPLETED\"}\n"));

        assertEquals("c1", docker.logContainerId);
        assertEquals(5, docker.logTail);
        assertTrue(docker.logFollow);
        assertEquals(List.of("logs:c1:5:true"), docker.calls);
        assertTrue(docker.logClosed, "a finished response must close the machine's stream handle");
    }

    @Test
    void aFailedLogStreamCarriesTheAgentsReasonAsItsLastRecord() throws Exception {
        MockHttpSession owner = signIn();
        docker.logFailure = "TIMED_OUT";

        MvcResult started = mvc.perform(
                        get("/api/v1/agents/{agentId}/docker/containers/{containerId}/logs", AGENT, "c1")
                                .session(owner))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();

        await().atMost(Duration.ofSeconds(5)).until(() -> docker.logClosed);
        mvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"failed\":\"TIMED_OUT\"}\n"));

        assertEquals(200, docker.logTail, "the documented default tail");
        assertFalse(docker.logFollow, "the documented default is a snapshot");
        assertTrue(docker.logClosed);
    }

    /**
     * The queue bound is a real end of the stream, not a silent drop: everything that fit is delivered, the
     * last record says why the rest is not coming, and the machine's handle is closed even if the drain thread
     * is stuck on the client that caused the backlog.
     */
    @Test
    void aClientThatFallsBehindGetsAnExplicitSlowConsumerFailureInsteadOfLostLines() throws Exception {
        MockHttpSession owner = signIn();
        docker.logChunks = IntStream.range(0, DockerLogStreamPump.DEFAULT_CHUNK_CAPACITY + 1)
                .mapToObj(index -> "line " + index)
                .toList();

        MvcResult started = mvc.perform(
                        get("/api/v1/agents/{agentId}/docker/containers/{containerId}/logs", AGENT, "c1")
                                .session(owner))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();

        await().atMost(Duration.ofSeconds(5)).until(() -> docker.logClosed);
        String body = mvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String[] records = body.split("\n");
        assertEquals(
                DockerLogStreamPump.DEFAULT_CHUNK_CAPACITY + 1,
                records.length,
                "the chunks that fit plus the one record that names the bound");
        assertEquals("{\"text\":\"line 0\"}", records[0]);
        assertEquals(
                "{\"failed\":\"" + DockerLogStreamPump.SLOW_CONSUMER + "\"}",
                records[records.length - 1],
                "the reader must be told the platform ended this stream, not left to infer it from silence");
        assertTrue(docker.logClosed, "the bound must stop the machine's stream, not only the HTTP response");
    }

    @Test
    void aTailOutsideItsBoundsIsRefusedBeforeAStreamOpens() throws Exception {
        MockHttpSession owner = signIn();

        mvc.perform(get("/api/v1/agents/{agentId}/docker/containers/{containerId}/logs", AGENT, "c1")
                        .session(owner)
                        .param("tail", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/agents/{agentId}/docker/containers/{containerId}/logs", AGENT, "c1")
                        .session(owner)
                        .param("tail", "1001"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/agents/{agentId}/docker/containers/{containerId}/logs", AGENT, "c1")
                        .session(owner)
                        .param("tail", "many"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_PARAMETER"));

        assertTrue(docker.calls.isEmpty(), "a refused tail must not reach the gateway or the machine");
    }

    @Test
    void aLogStreamWithoutASessionIsChallengedAndNeverReachesTheGateway() throws Exception {
        mvc.perform(get("/api/v1/agents/{agentId}/docker/containers/{containerId}/logs", AGENT, "c1"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("NOT_SIGNED_IN"));

        assertTrue(docker.calls.isEmpty());
    }

    @Test
    void anObserverMayNotReadContainerLogs() throws Exception {
        MockHttpSession viewer = signIn(VIEWER, VIEWER_SECRET);

        mvc.perform(get("/api/v1/agents/{agentId}/docker/containers/{containerId}/logs", AGENT, "c1")
                        .session(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        assertTrue(docker.calls.isEmpty(), "authorization must refuse before a stream is opened on the machine");
    }

    @Test
    void aLogOpenOnAMachineWithoutDockerIsAConflictWithItsOwnCode() throws Exception {
        MockHttpSession owner = signIn();
        docker.refuse = new DockerRejectedException(
                DockerRejectedException.Reason.NOT_SUPPORTED, "agent docker-box did not advertise docker");

        mvc.perform(get("/api/v1/agents/{agentId}/docker/containers/{containerId}/logs", AGENT, "c1")
                        .session(owner))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOCKER_NOT_SUPPORTED"));
    }

    @Test
    void anAgentThatNeverAdvertisedDockerIsAConflictWithItsOwnCode() throws Exception {
        MockHttpSession owner = signIn();
        docker.refuse = new DockerRejectedException(
                DockerRejectedException.Reason.NOT_SUPPORTED, "agent docker-box did not advertise docker");

        mvc.perform(get("/api/v1/agents/{agentId}/docker/containers", AGENT).session(owner))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOCKER_NOT_SUPPORTED"));
    }

    @Test
    void anActionIsAcceptedAsNoContentAndNamesItsContainer() throws Exception {
        MockHttpSession owner = signIn();

        mvc.perform(post("/api/v1/agents/{agentId}/docker/containers/{containerId}/restart", AGENT, "c1")
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/v1/agents/{agentId}/docker/containers/{containerId}/remove", AGENT, "c1")
                        .session(owner)
                        .with(csrf())
                        .param("force", "true"))
                .andExpect(status().isNoContent());

        assertEquals(
                List.of("restart:c1", "remove:c1:force"),
                docker.calls,
                "each path must carry its own action and the force flag, not a generic 'change'");
    }

    @Test
    void anEngineThatFailedIsABadGateway() throws Exception {
        MockHttpSession owner = signIn();
        docker.refuse =
                new DockerRejectedException(DockerRejectedException.Reason.FAILED, "the docker engine did not answer");

        mvc.perform(get("/api/v1/agents/{agentId}/docker/images", AGENT).session(owner))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("DOCKER_FAILED"));
    }

    @Test
    void aRegistryIsCreatedListedAndDeletedAndItsSecretIsNeverAnswered() throws Exception {
        MockHttpSession owner = signIn();
        String body = "{\"host\":\"Registry.Example.com\",\"username\":\"ops\",\"secret\":\"hunter2\"}";

        mvc.perform(post("/api/v1/docker-registries")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.host").value("registry.example.com"))
                .andExpect(jsonPath("$.username").value("ops"))
                .andExpect(jsonPath("$.secret").doesNotExist());

        mvc.perform(get("/api/v1/docker-registries").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].host").value("registry.example.com"));

        mvc.perform(post("/api/v1/docker-registries")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAME_TAKEN"));

        String id = JsonPath.read(
                mvc.perform(get("/api/v1/docker-registries").session(owner))
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.records[0].id");
        mvc.perform(delete("/api/v1/docker-registries/{id}", id).session(owner).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/docker-registries").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records").isEmpty());
    }

    @Test
    void aPullIsAcceptedThenWatchableAndAnImageRemovalIsNoContent() throws Exception {
        MockHttpSession owner = signIn();

        String body = mvc.perform(post("/api/v1/agents/{agentId}/docker/images/pull", AGENT)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"image\":\"nginx:1.27\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.pullId").exists())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String pullId = JsonPath.read(body, "$.pullId");

        // The pull runs on the worker, so the watch route is read until it reports the terminal state. The
        // fixed-iteration sleep loop this replaces could pass a slow worker by reading the last sample anyway.
        await().atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(10))
                .untilAsserted(() -> {
                    String answer = mvc.perform(
                                    get("/api/v1/agents/{agentId}/docker/images/pulls/{pullId}", AGENT, pullId)
                                            .session(owner))
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsString();
                    assertEquals(
                            "SUCCEEDED",
                            JsonPath.read(answer, "$.state"),
                            "the pull finished on the worker and the watch route saw it");
                });
        assertEquals(List.of("pull:nginx:1.27:anonymous"), docker.calls);

        mvc.perform(post("/api/v1/agents/{agentId}/docker/images/remove", AGENT)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"image\":\"nginx:1.27\",\"force\":true}"))
                .andExpect(status().isNoContent());
        assertEquals("remove-image:nginx:1.27:force", docker.calls.get(1));
    }

    /**
     * The whole polling shape in one reading: the POST answers only an id, each poll returns the chunks after the
     * sequence the caller already has, the terminal appears once, and output that raced the exit is dropped.
     */
    @Test
    void anExecSessionIsStartedPolledIncrementallyAndEndsWithItsExitCode() throws Exception {
        MockHttpSession owner = signIn();
        String execId = startExec(owner, AGENT, "c1", "[\"sh\",\"-l\"]", "\"root\"");

        assertEquals("c1", docker.execContainerId);
        assertEquals(List.of("sh", "-l"), docker.execCommand, "argv must reach the gateway as separate arguments");
        assertEquals("root", docker.execUser);
        assertEquals(List.of("exec:c1"), docker.calls);

        docker.execListener.output(DockerExecStream.STDOUT, "hello\n");
        docker.execListener.output(DockerExecStream.STDERR, "oops");

        String first = view(owner, AGENT, "c1", execId, 0);
        assertEquals(2, (int) JsonPath.read(first, "$.chunks.length()"));
        assertEquals(1, (int) JsonPath.read(first, "$.chunks[0].seq"));
        assertEquals("STDOUT", JsonPath.read(first, "$.chunks[0].stream"));
        assertEquals("hello\n", JsonPath.read(first, "$.chunks[0].text"));
        assertEquals(2, (int) JsonPath.read(first, "$.chunks[1].seq"));
        assertEquals("STDERR", JsonPath.read(first, "$.chunks[1].stream"));
        assertEquals(true, JsonPath.read(first, "$.running"));
        assertNull(JsonPath.read(first, "$.exitCode"));
        assertNull(JsonPath.read(first, "$.failed"));

        String second = view(owner, AGENT, "c1", execId, 2);
        assertEquals(0, (int) JsonPath.read(second, "$.chunks.length()"));

        docker.execListener.exit(7);
        docker.execListener.output(DockerExecStream.STDOUT, "after the exit");
        String ended = view(owner, AGENT, "c1", execId, 0);
        assertEquals(7, (int) JsonPath.read(ended, "$.exitCode"));
        assertEquals(false, JsonPath.read(ended, "$.running"));
        assertNull(JsonPath.read(ended, "$.failed"));
        assertEquals(
                2,
                (int) JsonPath.read(ended, "$.chunks.length()"),
                "output that raced the exit must not be appended after the terminal");
    }

    @Test
    void inputCloseAndCancelReachTheHandleAndCancelEndsTheView() throws Exception {
        MockHttpSession owner = signIn();
        String execId = startExec(owner, AGENT, "c1", "[\"cat\"]", null);

        mvc.perform(post(
                                "/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}/input",
                                AGENT,
                                "c1",
                                execId)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"echo hi\\n\"}"))
                .andExpect(status().isNoContent());
        assertEquals(List.of("echo hi\n"), docker.execInputs);

        mvc.perform(post(
                                "/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}/close",
                                AGENT,
                                "c1",
                                execId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isNoContent());
        assertTrue(docker.execInputClosed, "close is an end of stdin, not an end of the process");

        mvc.perform(delete(
                                "/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}",
                                AGENT,
                                "c1",
                                execId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isNoContent());
        // Releasing the machine's handle happens on its own thread, by design: closing a transport can wait on
        // a socket and this one belongs to an HTTP request. The 204 is the decision, the close is its
        // consequence - so wait for the consequence instead of reading a flag another thread has not set yet.
        long released = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (!docker.execClosed && System.nanoTime() < released) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        assertTrue(docker.execClosed, "cancel must release the machine's handle");

        String ended = view(owner, AGENT, "c1", execId, 0);
        assertEquals(false, JsonPath.read(ended, "$.running"));
        assertEquals("CANCELLED", JsonPath.read(ended, "$.failed"));
        assertNull(JsonPath.read(ended, "$.exitCode"));
    }

    @Test
    void anExecFailureIsReportedAsTheSessionsTerminal() throws Exception {
        MockHttpSession owner = signIn();
        String execId = startExec(owner, AGENT, "c1", "[\"sh\"]", null);

        docker.execListener.failed("ENGINE_UNAVAILABLE");
        String status = view(owner, AGENT, "c1", execId, 0);

        assertEquals("ENGINE_UNAVAILABLE", JsonPath.read(status, "$.failed"));
        assertEquals(false, JsonPath.read(status, "$.running"));
        assertNull(JsonPath.read(status, "$.exitCode"));
    }

    /**
     * An id is only readable inside the tuple that opened it. Another machine, another container and a
     * malformed id all answer the same 404, so a caller cannot probe which sessions exist elsewhere.
     */
    @Test
    void anUnknownOrOutOfScopeExecIdIsNotFound() throws Exception {
        MockHttpSession owner = signIn();
        String execId = startExec(owner, AGENT, "c1", "[\"sh\"]", null);
        String unknown = UUID.randomUUID().toString();

        mvc.perform(get("/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}", AGENT, "c1", unknown)
                        .session(owner))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(get(
                                "/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}",
                                AGENT,
                                "c1",
                                "not-a-uuid")
                        .session(owner))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(get(
                                "/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}",
                                OTHER_AGENT,
                                "c1",
                                execId)
                        .session(owner))
                .andExpect(status().isNotFound());
        mvc.perform(get(
                                "/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}",
                                AGENT,
                                "another-container",
                                execId)
                        .session(owner))
                .andExpect(status().isNotFound());

        mvc.perform(post(
                                "/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}/input",
                                AGENT,
                                "c1",
                                unknown)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"x\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(post(
                                "/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}/close",
                                AGENT,
                                "c1",
                                unknown)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(delete(
                                "/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}",
                                AGENT,
                                "c1",
                                unknown)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isNotFound());

        assertTrue(docker.execInputs.isEmpty(), "a 404 must not write to a session");
        assertFalse(docker.execClosed, "a 404 must not close a session it did not find");
    }

    @Test
    void anObserverMayNotStartPollOrTypeIntoAnExecSession() throws Exception {
        MockHttpSession owner = signIn();
        String execId = startExec(owner, AGENT, "c1", "[\"sh\"]", null);
        MockHttpSession viewer = signIn(VIEWER, VIEWER_SECRET);

        mvc.perform(post("/api/v1/agents/{agentId}/docker/containers/{containerId}/exec", AGENT, "c2")
                        .session(viewer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"command\":[\"sh\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}", AGENT, "c1", execId)
                        .session(viewer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(post(
                                "/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}/input",
                                AGENT,
                                "c1",
                                execId)
                        .session(viewer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(
                                "/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}/close",
                                AGENT,
                                "c1",
                                execId)
                        .session(viewer)
                        .with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(delete(
                                "/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}",
                                AGENT,
                                "c1",
                                execId)
                        .session(viewer)
                        .with(csrf()))
                .andExpect(status().isForbidden());

        assertTrue(docker.execInputs.isEmpty(), "authorization must refuse before the handle is written to");
        assertFalse(docker.execInputClosed);
        assertFalse(docker.execClosed);
        assertEquals(List.of("exec:c1"), docker.calls, "the refused start must never reach the gateway");
    }

    @Test
    void anExecOpenOnAMachineWithoutDockerIsAConflict() throws Exception {
        MockHttpSession owner = signIn();
        docker.refuse = new DockerRejectedException(
                DockerRejectedException.Reason.NOT_SUPPORTED, "agent docker-box did not advertise docker");

        mvc.perform(post("/api/v1/agents/{agentId}/docker/containers/{containerId}/exec", AGENT, "c1")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"command\":[\"sh\"]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOCKER_NOT_SUPPORTED"));
    }

    @Test
    void aMissingOrEmptyCommandIsRefusedBeforeTheMachineIsAsked() throws Exception {
        MockHttpSession owner = signIn();

        mvc.perform(post("/api/v1/agents/{agentId}/docker/containers/{containerId}/exec", AGENT, "c1")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/agents/{agentId}/docker/containers/{containerId}/exec", AGENT, "c1")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"command\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        assertTrue(docker.calls.isEmpty(), "a refused argv must not reach the gateway");
    }

    /**
     * The buffer bound is a real end of the session, not a silent drop: the chunks that fit are readable, the
     * last answer says why the rest is not coming, and the machine's handle is closed.
     */
    @Test
    void aClientThatFallsBehindEndsWithSlowConsumer() throws Exception {
        MockHttpSession owner = signIn();
        String execId = startExec(owner, AGENT, "c1", "[\"sh\"]", null);

        for (int index = 0; index < 2_001; index++) {
            docker.execListener.output(DockerExecStream.STDOUT, "line " + index);
        }

        await().atMost(Duration.ofSeconds(5)).until(() -> docker.execClosed);
        String status = view(owner, AGENT, "c1", execId, 0);
        assertEquals("SLOW_CONSUMER", JsonPath.read(status, "$.failed"));
        assertEquals(false, JsonPath.read(status, "$.running"));
        assertEquals(2_000, (int) JsonPath.read(status, "$.chunks.length()"));
        assertEquals(2_000, (int) JsonPath.read(status, "$.chunks[1999].seq"));
    }

    private String startExec(
            MockHttpSession session, AgentId agent, String containerId, String commandJson, String userJson)
            throws Exception {
        String body = "{\"command\":" + commandJson + (userJson == null ? "" : ",\"user\":" + userJson) + "}";
        String answer = mvc.perform(
                        post("/api/v1/agents/{agentId}/docker/containers/{containerId}/exec", agent, containerId)
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.execId").exists())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonPath.read(answer, "$.execId");
    }

    private String view(MockHttpSession session, AgentId agent, String containerId, String execId, long after)
            throws Exception {
        return mvc.perform(get(
                                "/api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}",
                                agent,
                                containerId,
                                execId)
                        .session(session)
                        .param("after", Long.toString(after)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
    }

    private MockHttpSession signIn() throws Exception {
        return signIn(ADMIN, ADMIN_SECRET);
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

    @TestConfiguration(proxyBeanMethods = false)
    static class StubConfiguration {

        @Bean
        @Primary
        StubGateway stubDockerGateway() {
            return new StubGateway();
        }
    }

    /** A gateway that answers from settable fields and records which list was asked for. */
    static final class StubGateway implements DockerGateway {

        volatile List<DockerContainersResult.Container> containers = List.of();
        volatile List<DockerImagesResult.Image> images = List.of();
        volatile List<DockerNetworksResult.Network> networks = List.of();
        volatile List<DockerVolumesResult.Volume> volumes = List.of();
        volatile boolean truncated;
        volatile RuntimeException refuse;
        volatile List<String> logChunks = List.of();
        volatile DockerLogCloseReason logCloseReason;
        volatile String logFailure;
        volatile DockerLogListener logListener;
        volatile String logContainerId;
        volatile int logTail = -1;
        volatile boolean logFollow;
        volatile boolean logClosed;
        volatile String execContainerId;
        volatile List<String> execCommand;
        volatile String execUser;
        volatile DockerExecListener execListener;
        volatile boolean execClosed;
        volatile boolean execInputClosed;
        final List<String> execInputs = new ArrayList<>();
        final List<String> calls = new ArrayList<>();

        void reset() {
            containers = List.of();
            images = List.of();
            networks = List.of();
            volumes = List.of();
            truncated = false;
            refuse = null;
            logChunks = List.of();
            logCloseReason = null;
            logFailure = null;
            logListener = null;
            logContainerId = null;
            logTail = -1;
            logFollow = false;
            logClosed = false;
            execContainerId = null;
            execCommand = null;
            execUser = null;
            execListener = null;
            execClosed = false;
            execInputClosed = false;
            execInputs.clear();
            calls.clear();
        }

        @Override
        public DockerListing<DockerContainersResult.Container> containers(AgentRecord agent) {
            calls.add("containers");
            failIfAsked();
            return new DockerListing<>(containers, truncated);
        }

        @Override
        public DockerListing<DockerImagesResult.Image> images(AgentRecord agent) {
            calls.add("images");
            failIfAsked();
            return new DockerListing<>(images, truncated);
        }

        @Override
        public DockerListing<DockerNetworksResult.Network> networks(AgentRecord agent) {
            calls.add("networks");
            failIfAsked();
            return new DockerListing<>(networks, truncated);
        }

        @Override
        public DockerListing<DockerVolumesResult.Volume> volumes(AgentRecord agent) {
            calls.add("volumes");
            failIfAsked();
            return new DockerListing<>(volumes, truncated);
        }

        @Override
        public void act(AgentRecord agent, DockerContainerAction action, String containerId, boolean force) {
            calls.add(action.name().toLowerCase(Locale.ROOT) + ":" + containerId + (force ? ":force" : ""));
            failIfAsked();
        }

        /**
         * Captures the listener and its request shape, then replays the events the test set. The handle is
         * controlled by the test too, so an assertion can tell whether the HTTP side closed the machine's end.
         */
        @Override
        public DockerLogStream openLogs(
                AgentRecord agent, String containerId, int tail, boolean follow, DockerLogListener listener) {
            calls.add("logs:" + containerId + ":" + tail + ":" + follow);
            logContainerId = containerId;
            logTail = tail;
            logFollow = follow;
            logListener = listener;
            failIfAsked();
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

        /**
         * Captures the listener and the request shape, then hands back a handle the test can inspect. Events are
         * replayed by the test after the route answered, which is the real order: the gateway returns while the
         * process is still running.
         */
        @Override
        public DockerExec openExec(
                AgentRecord agent, String containerId, List<String> command, String user, DockerExecListener listener) {
            calls.add("exec:" + containerId);
            execContainerId = containerId;
            execCommand = command;
            execUser = user;
            execListener = listener;
            failIfAsked();
            return new DockerExec() {
                @Override
                public void input(String text) {
                    execInputs.add(text);
                }

                @Override
                public void closeInput() {
                    execInputClosed = true;
                }

                @Override
                public void close() {
                    execClosed = true;
                }
            };
        }

        @Override
        public void pull(
                AgentRecord agent,
                String image,
                String registryHost,
                DockerRegistryCredentials credentials,
                Consumer<DockerPullProgress> progress) {
            calls.add("pull:" + image + (credentials == null ? ":anonymous" : ":authenticated"));
            failIfAsked();
        }

        @Override
        public void removeImage(AgentRecord agent, String image, boolean force) {
            calls.add("remove-image:" + image + (force ? ":force" : ""));
            failIfAsked();
        }

        private void failIfAsked() {
            if (refuse != null) {
                throw refuse;
            }
        }
    }
}
