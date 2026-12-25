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
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.asset.core.usecase.CancelTransferUseCase;
import com.lightningpom.asset.core.usecase.PullFileUseCase;
import com.lightningpom.contract.support.ContractBoundaryAuth;
import com.lightningpom.contract.support.ContractPasswordHasherConfiguration;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FilePullGateway.FilePull;
import com.lightningpom.core.port.FilePullGateway.Pulled;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FilePushGateway.FilePush;
import com.lightningpom.core.port.FilePushGateway.Pushed;
import com.lightningpom.core.port.FileTransferControl;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.PushFileUseCase;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.FileEntry;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.assertj.core.api.Assertions;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeAll;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The HTTP face of a file transfer. The gateway is a recording fake, so this proves the things a fake can
 * prove and a contract test cannot: an upload is on disk before the agent is told anything, a refusal is a
 * status code rather than a half-written 200, an observer is stopped by the use case, and a request that came
 * in over the network writes both audit events.
 *
 * <p>The byte-exact crossing is {@code next-contract-tests}' job, against a real agent session.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret",
            "lightningpom.transfer.spool-directory=target/file-api-spool",
            "lightningpom.transfer.max-file-bytes=4096",
            // Web slice: a fixture hands MockMvc a MockHttpSession; the shared JDBC session store belongs to the
            // cluster gate.
            "spring.autoconfigure.exclude=org.springframework.boot.session.jdbc.autoconfigure.JdbcSessionAutoConfiguration"
        })
@Import({ContractPasswordHasherConfiguration.class, ContractBoundaryAuth.TestAuth.class})
public class FileApiTest {

    /** Random per run: the file outlives the context, so a fixed name would carry the previous run's rows into this one. */
    private static final String DATABASE = "target/file-api-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static final String ADMIN = "sre_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final Path SPOOL = Path.of("target/file-api-spool");
    private static final byte[] CONTENT =
            "the file that crossed the boundary\n".repeat(40).getBytes(StandardCharsets.UTF_8);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private AgentStore agents;

    @Autowired
    private RecordingBrowseGateway browseGateway;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @Autowired
    private AuditRecorder audit;

    @Autowired
    private RecordingPushGateway pushGateway;

    @Autowired
    private RecordingPullGateway pullGateway;

    @Autowired
    private RecordingTransferControl control;

    @Autowired
    private TransferLedger ledger;

    @BeforeAll
    static void startFromAnEmptyDatabase() throws IOException {
        Files.deleteIfExists(Path.of("target/file-api-test.db"));
        deleteTree(SPOOL);
    }

    @BeforeEach
    void forgetWhatTheGatewaysSaw() {
        pushGateway.requests.clear();
        pushGateway.delivered.clear();
        pushGateway.failure = null;
        pullGateway.requests.clear();
        pullGateway.failure = null;
        pullGateway.content = new byte[0];
        browseGateway.entries = List.of();
        browseGateway.truncated = false;
        browseGateway.text = new FileBrowseGateway.Text("", 0, false, false);
        control.requests.clear();
        control.failure = null;
    }

    @TestConfiguration
    static class Gateways {

        @Bean
        @Primary
        RecordingPushGateway recordingPushGateway() {
            return new RecordingPushGateway();
        }

        @Bean
        @Primary
        RecordingPullGateway recordingPullGateway() {
            return new RecordingPullGateway();
        }

        @Bean
        @Primary
        RecordingBrowseGateway recordingBrowseGateway() {
            return new RecordingBrowseGateway();
        }

        @Bean
        @Primary
        RecordingTransferControl recordingTransferControl() {
            return new RecordingTransferControl();
        }
    }

    /**
     * The CSRF filter sits in front of authentication, so an anonymous upload is refused with 403 rather than
     * the 401 an anonymous GET gets. Either way nothing reaches the use case: the point of this test is that
     * the request is stopped before the control plane writes a stranger's file to its own disk.
     */
    @Test
    void anOperatorBrowsesRootsDirectoriesAndText() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enroll("browse-box");
        browseGateway.entries = List.of(FileEntry.root("files"));

        mvc.perform(get("/api/v1/agents/" + agent + "/files/roots").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("files"));

        browseGateway.entries = List.of(new FileEntry("hello.txt", "hello.txt", false, 5, 3));
        mvc.perform(get("/api/v1/agents/" + agent + "/files/browse")
                        .session(owner)
                        .param("rootId", "files")
                        .param("path", ""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].path").value("hello.txt"));

        browseGateway.text = new FileBrowseGateway.Text("hello", 5, false, false);
        mvc.perform(get("/api/v1/agents/" + agent + "/files/text")
                        .session(owner)
                        .param("rootId", "files")
                        .param("path", "hello.txt"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.text").value("hello"))
                .andExpect(jsonPath("$.binary").value(false));
    }

    /**
     * A directory the agent cut at its listing window comes back marked, so the browser can say the
     * listing is not the whole directory. The fact travels in a header and the body keeps the array
     * shape every client already reads - a body wrapper would break them for an advisory fact.
     */
    @Test
    void aDirectoryTheAgentCutSaysSoInTheHeader() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId agent = enroll("browse-box-cut");
        browseGateway.entries = List.of(new FileEntry("hello.txt", "hello.txt", false, 5, 3));

        browseGateway.truncated = false;
        mvc.perform(get("/api/v1/agents/" + agent + "/files/browse")
                        .session(owner)
                        .param("rootId", "files")
                        .param("path", ""))
                .andExpect(status().isOk())
                .andExpect(header().string(FileController.TRUNCATED_HEADER, "false"))
                .andExpect(jsonPath("$[0].path").value("hello.txt"));

        browseGateway.truncated = true;
        mvc.perform(get("/api/v1/agents/" + agent + "/files/browse")
                        .session(owner)
                        .param("rootId", "files")
                        .param("path", ""))
                .andExpect(status().isOk())
                .andExpect(header().string(FileController.TRUNCATED_HEADER, "true"))
                .andExpect(jsonPath("$[0].path").value("hello.txt"));
    }

    @Test
    void anUploadFromANobodyIsStoppedAtTheGate() throws Exception {
        mvc.perform(multipart("/api/v1/agents/" + UUID.randomUUID() + "/files")
                        .file(new MockMultipartFile("file", "app.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/app.jar"))
                .andExpect(status().isForbidden());

        assertThat(pushGateway.requests).isEmpty();
        assertUploadSpoolIsEmpty();
    }

    /**
     * CSRF is the first gate a multipart POST meets, and it is in front of the spool: a request that cannot
     * say where it came from never gets to make the control plane write a customer's file to its own disk.
     */
    @Test
    void anUploadWithoutACsrfTokenIsRefusedBeforeItIsSpooled() throws Exception {
        MockHttpSession session = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(multipart("/api/v1/agents/" + UUID.randomUUID() + "/files")
                        .file(new MockMultipartFile("file", "app.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/app.jar")
                        .session(session))
                .andExpect(status().isForbidden());

        assertThat(pushGateway.requests).isEmpty();
        assertUploadSpoolIsEmpty();
    }

    /**
     * Leaving a required piece out is the same class of caller mistake as sending a wrong one, so it gets the
     * same shape of answer. Measured before these two assertions existed: {@code path} omitted came back 400
     * with an empty body — no field to read — while {@code ?limit=-5} answers
     * {@code limit must be between 1 and 200, got -5}. The file part is asked here too because it travels a
     * different Spring exception than a query parameter does.
     */
    @Test
    void aRequiredParameterLeftOutIsRefusedNamingWhichOneItWas() throws Exception {
        MockHttpSession session = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(multipart("/api/v1/agents/" + UUID.randomUUID() + "/files")
                        .session(session)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "app.jar", null, CONTENT))
                        .param("rootId", "apps"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("path is required"));

        assertThat(pushGateway.requests).isEmpty();
        assertUploadSpoolIsEmpty();
    }

    /**
     * The file part travels a different Spring exception than a query parameter does, so it gets its own test:
     * one handler can be missing while the other works, and a single test would report that as one red line
     * instead of naming which half has no caller watching it.
     */
    @Test
    void aRequiredFilePartLeftOutIsRefusedNamingThePart() throws Exception {
        MockHttpSession session = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(multipart("/api/v1/agents/" + UUID.randomUUID() + "/files")
                        .session(session)
                        .with(csrf())
                        .param("rootId", "apps")
                        .param("path", "deploy/app.jar"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("file is required"));

        assertThat(pushGateway.requests).isEmpty();
        assertUploadSpoolIsEmpty();
    }

    /**
     * The same refusal shape on the other kind of parameter this delivery converts: {@code replace} is a
     * boolean, and "maybe" is neither of the two answers it accepts. Asked here rather than only on the ops
     * route because the handler is shared — the wording must follow the target type, not the route, and the
     * spool and the gateway must still see nothing.
     */
    @Test
    void aReplaceFlagThatIsNotABooleanIsRefusedBeforeAnythingIsSpooled() throws Exception {
        MockHttpSession session = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(multipart("/api/v1/agents/" + UUID.randomUUID() + "/files")
                        .session(session)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "app.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/app.jar")
                        .param("replace", "maybe"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("replace must be true or false, got maybe"));

        assertThat(pushGateway.requests).isEmpty();
        assertUploadSpoolIsEmpty();
    }

    @Test
    void anObserverMayNeitherSendAFileNorTakeOne() throws Exception {
        AgentId id = enroll("web-observer");
        MockHttpSession observer = signInObserver();
        int mark = transfers().size();

        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(observer)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "app.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/app.jar"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("PUSH_FILE")));

        mvc.perform(get("/api/v1/agents/" + id + "/files/content")
                        .session(observer)
                        .param("rootId", "apps")
                        .param("path", "logs/app.log"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("PULL_FILE")));

        assertThat(pushGateway.requests).isEmpty();
        assertThat(pullGateway.requests).isEmpty();
        assertThat(transfers()).hasSize(mark);
    }

    /**
     * The reason a push cannot be a stream: the agent is handed a size and a digest, and both can only come
     * from bytes somebody already holds. So the part has to be a real file on this machine by the time the
     * gateway sees it — which is what the recording gateway is here to look at.
     */
    @Test
    void anUploadIsOnDiskBeforeTheAgentHearsAboutIt() throws Exception {
        AgentId id = enroll("web-push");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        int mark = transfers().size();

        MvcResult result = mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "app.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/app.jar"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sizeBytes").value(CONTENT.length))
                .andReturn();

        FilePush request = pushGateway.requests.getFirst();
        // The spool builds this path with the platform's own separators; a literal "/" here only passes on
        // the machine whose filesystem happens to use them.
        assertThat(String.valueOf(request.source()).replace(File.separatorChar, '/'))
                .startsWith("target/file-api-spool/uploads/");
        assertThat(pushGateway.delivered.getFirst())
                .as("the bytes the agent was promised, read at that moment")
                .isEqualTo(CONTENT);

        String body = result.getResponse().getContentAsString();
        String transferId = JsonPath.read(body, "$.transferId");
        String sha256 = JsonPath.read(body, "$.sha256");
        assertThat(transferId).isEqualTo(request.transferId());
        assertThat(sha256).isEqualTo(sha256Hex(CONTENT));

        TransferLedger.Transfer row =
                ledger.find(TenantId.STANDALONE, transferId).orElseThrow();
        assertThat(row.state()).isEqualTo(TransferLedger.State.COMPLETED);
        assertThat(row.sizeBytes()).isEqualTo(CONTENT.length);
        assertThat(row.bytesTransferred()).isEqualTo(CONTENT.length);
        assertThat(row.sha256()).isEqualTo(sha256Hex(CONTENT));

        List<AuditChainEntry> events = transfers().subList(mark, transfers().size());
        assertThat(events)
                .extracting(entry -> entry.event().action())
                .containsExactly(PushFileUseCase.START_ACTION, PushFileUseCase.FINISH_ACTION);
        assertThat(events).allMatch(entry -> entry.event().target().equals("file/" + transferId));
        // The declaration has to be on the record before any byte moved, not only in the summary afterwards:
        // that is what lets a reader tell "the file the operator meant" from "the file that arrived".
        assertThat(events.getFirst().event().detail())
                .contains("outcome=started", "sizeBytes=" + CONTENT.length, "sha256=" + sha256Hex(CONTENT));
        assertThat(events.get(1).event().detail())
                .contains("outcome=ok", "sizeBytes=" + CONTENT.length, "sha256=" + sha256Hex(CONTENT));

        assertUploadSpoolIsEmpty();
        assertThat(request.source())
                .as("the answer is delivered, the upload is not kept")
                .doesNotExist();
    }

    @Test
    void aPartPastThePlatformsCeilingIsRefusedAndLeavesNothingBehind() throws Exception {
        AgentId id = enroll("web-large");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        int mark = transfers().size();

        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "big.bin", null, new byte[8 * 1024]))
                        .param("rootId", "apps")
                        .param("path", "deploy/big.bin"))
                .andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.error").value(containsString("4096")));

        assertThat(pushGateway.requests).isEmpty();
        assertThat(transfers()).hasSize(mark);
        assertUploadSpoolIsEmpty();
    }

    @Test
    void anEmptyPartIsABadRequestNotATransfer() throws Exception {
        AgentId id = enroll("web-empty");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "nothing.jar", null, new byte[0]))
                        .param("rootId", "apps")
                        .param("path", "deploy/nothing.jar"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("empty")));

        assertThat(pushGateway.requests).isEmpty();
        assertUploadSpoolIsEmpty();
    }

    @Test
    void aPullWritesTheContentOutAndTakesItsSpoolFileBack() throws Exception {
        AgentId id = enroll("web-pull");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        int mark = transfers().size();
        pullGateway.content = CONTENT;

        mvc.perform(get("/api/v1/agents/" + id + "/files/content")
                        .session(owner)
                        .param("rootId", "apps")
                        .param("path", "logs/app.log"))
                .andExpect(status().isOk())
                .andExpect(content().bytes(CONTENT))
                .andExpect(header().string(HttpHeaders.CONTENT_LENGTH, String.valueOf(CONTENT.length)))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"app.log\""))
                .andExpect(header().string("X-File-Sha256", sha256Hex(CONTENT)));

        assertThat(pullGateway.requests.getFirst().destination()).doesNotExist();
        assertThat(transfers().subList(mark, transfers().size()))
                .extracting(entry -> entry.event().action())
                .containsExactly(PullFileUseCase.START_ACTION, PullFileUseCase.FINISH_ACTION);
    }

    /**
     * The status has to be decided before the first byte, and it is: by the time anything is written to the
     * response this request already holds a verified file. A refusal therefore arrives as JSON, not as a
     * truncated log wearing a 200 — which is what the old file manager served its users.
     */
    @Test
    void aRefusedPullIsAStatusCodeAndNotAHalfWrittenFile() throws Exception {
        AgentId id = enroll("web-pull-refused");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        int mark = transfers().size();
        pullGateway.failure =
                new FileTransferRejectedException(ErrorCode.INVALID_REQUEST, "the path climbs out of the root");

        mvc.perform(get("/api/v1/agents/" + id + "/files/content")
                        .session(owner)
                        .param("rootId", "apps")
                        .param("path", "../secret.txt"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").value(containsString("climbs out of the root")));

        List<AuditChainEntry> events = transfers().subList(mark, transfers().size());
        assertThat(events)
                .extracting(entry -> entry.event().action())
                .containsExactly(PullFileUseCase.START_ACTION, PullFileUseCase.FINISH_ACTION);
        assertThat(events.get(1).event().detail())
                .contains("outcome=failed", "code=INVALID_REQUEST", "climbs out of the root");
    }

    @Test
    void aPeerThatStoppedAnsweringIsATimeoutAndNotABadRequest() throws Exception {
        AgentId id = enroll("web-pull-timeout");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        pullGateway.failure = new FileTransferRejectedException(ErrorCode.TIMEOUT, "agent stopped answering");

        mvc.perform(get("/api/v1/agents/" + id + "/files/content")
                        .session(owner)
                        .param("rootId", "apps")
                        .param("path", "logs/app.log"))
                .andExpect(status().isGatewayTimeout());
    }

    /**
     * The agent distinguishes "you asked for something I will not serve" from "I tried and my own disk
     * disappointed me", and the platform has to keep that distinction alive for the caller.
     *
     * <p>{@code FilePullServing} answers a policy refusal with {@code INVALID_REQUEST} and reserves
     * {@code INTERNAL} for an {@code IOException} while reading the file. Before this test, both arrived as 400
     * — a status whose whole meaning is "change what you sent" — so a machine failing to read its own file was
     * reported as the caller's mistake, and the caller, who had sent a correct request, had nothing to change.
     */
    @Test
    void aMachineThatCannotReadItsOwnFileDoesNotBlameTheRequest() throws Exception {
        AgentId id = enroll("web-pull-internal");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        pullGateway.failure =
                new FileTransferRejectedException(ErrorCode.INTERNAL, "cannot read app.log: Input length = 1");

        mvc.perform(get("/api/v1/agents/" + id + "/files/content")
                        .session(owner)
                        .param("rootId", "apps")
                        .param("path", "logs/app.log"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("INTERNAL: cannot read app.log: Input length = 1"));

        assertThat(pushGateway.requests).isEmpty();
    }

    /**
     * A push that the far end refuses has to be visible in the chain too; otherwise the trail says "nothing
     * happened" for the one case an operator most wants to ask about later.
     */
    @Test
    void aPushTheAgentRefusesEndsItsTrailWithTheReason() throws Exception {
        AgentId id = enroll("web-push-refused");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        int mark = transfers().size();
        pushGateway.failure =
                new FileTransferRejectedException(ErrorCode.NOT_SUPPORTED, "this agent has no file roots");

        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "app.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/app.jar"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("NOT_SUPPORTED")));

        List<AuditChainEntry> events = transfers().subList(mark, transfers().size());
        assertThat(events).hasSize(2);
        assertThat(events.getFirst().event().action()).isEqualTo(PushFileUseCase.START_ACTION);
        assertThat(events.get(1).event().detail()).contains("outcome=failed", "code=NOT_SUPPORTED");
        assertUploadSpoolIsEmpty();
    }

    /**
     * The frame-budget refusal is a third ceiling on the same act as the container's and the spool's, and it
     * has to arrive as the same status they do: an operator reading 400 would go and re-check a request that
     * was perfectly well formed, when what has to change is the deployment's block size or the file.
     */
    @Test
    void aTransferWhoseAnswerWouldNotFitAFrameIsAnsweredWithTheSizeStatus() throws Exception {
        AgentId id = enroll("web-push-too-wide");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        int mark = transfers().size();
        pushGateway.failure = new FileTransferRejectedException(
                ErrorCode.TOO_LARGE,
                "45001 bytes in 1-byte blocks is 45001 blocks, and an answer naming that many does not"
                        + " fit one frame (45000 is the limit). At least 2 bytes per block would.");

        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "big.bin", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/big.bin"))
                .andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.error").value(containsString("TOO_LARGE")));

        List<AuditChainEntry> events = transfers().subList(mark, transfers().size());
        assertThat(events.get(1).event().detail()).contains("outcome=failed", "code=TOO_LARGE", "45001 blocks");
    }

    @Test
    void anAgentThatIsNotThereIsNoServiceAndNoTrail() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        int mark = transfers().size();

        mvc.perform(multipart("/api/v1/agents/" + UUID.randomUUID() + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "app.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/app.jar"))
                .andExpect(status().isServiceUnavailable());

        assertThat(pushGateway.requests).isEmpty();
        assertThat(transfers()).hasSize(mark);
        assertUploadSpoolIsEmpty();
    }

    /**
     * The name is the only part of a peer-supplied path that reaches a response header, so it is reduced to
     * characters that cannot close the quote it sits in. Control characters are not sanitized: they are
     * refused by the port record before the agent is ever asked, which the next test pins.
     */
    @Test
    void aNameThatCouldCloseItsOwnQuotesComesBackSanitised() throws Exception {
        AgentId id = enroll("web-pull-name");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        pullGateway.content = CONTENT;

        mvc.perform(get("/api/v1/agents/" + id + "/files/content")
                        .session(owner)
                        .param("rootId", "apps")
                        .param("path", "logs/two\"name;yes.log"))
                .andExpect(status().isOk())
                .andExpect(
                        header().string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"two_name_yes.log\""));
    }

    /**
     * A path carrying a line break would otherwise be sent all the way to the agent, refused there, and land
     * in the audit detail as the agent's own message. The port refuses it at the boundary: 400, no session
     * traffic, no trail.
     */
    @Test
    void aPathWithControlCharactersIsRefusedBeforeTheAgentIsAsked() throws Exception {
        AgentId id = enroll("web-pull-control");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        int mark = transfers().size();

        mvc.perform(get("/api/v1/agents/" + id + "/files/content")
                        .session(owner)
                        .param("rootId", "apps")
                        .param("path", "logs/two\r\nX-Injected: yes.log"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("control characters")));

        assertThat(pullGateway.requests).isEmpty();
        assertThat(transfers()).hasSize(mark);
    }

    @Test
    void aFileNameNobodyGaveIsStillASafeHeader() throws Exception {
        AgentId id = enroll("web-pull-dot");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        pullGateway.content = CONTENT;

        mvc.perform(get("/api/v1/agents/" + id + "/files/content")
                        .session(owner)
                        .param("rootId", "apps")
                        .param("path", "logs/.."))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"file\""));
    }

    /**
     * A transfer the agent refuses still has to leave the ledger saying so. Asserted through the assembled
     * application rather than a fake, because the claim is about wiring: the row a push registers is closed
     * in the same transaction as its finish event, so nothing stays {@code IN_FLIGHT} after a request that
     * already failed. A row left at in-flight reads as "a transfer is still moving" an hour later, which is
     * the failure the old project's never-evicted map taught us about.
     *
     * <p>The transfer id is the controller's to mint, so this goes through the agent's rows instead of
     * looking one id up: what is being proven is that no row this request created is left open.
     */
    @Test
    void aRefusedPushLeavesNoTransferLookingLikeItIsStillRunning() throws Exception {
        AgentId id = enroll("web-ledger-refused");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        pushGateway.failure =
                new FileTransferRejectedException(ErrorCode.INVALID_REQUEST, "the path climbs out of the root");

        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "app.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "../escaped.jar"))
                .andExpect(status().isBadRequest());

        List<TransferLedger.Transfer> rows = ledger.recent(TenantId.STANDALONE, id, 10);
        assertThat(rows).as("the push registered the transfer before it failed").isNotEmpty();
        assertThat(rows).allMatch(row -> row.state() != TransferLedger.State.IN_FLIGHT);
        assertThat(rows.getFirst().state()).isEqualTo(TransferLedger.State.FAILED);
    }

    /**
     * The list endpoint over the same application that just wrote a row: this is where "the ledger is
     * readable" stops being a claim about a port and becomes a claim about a deployment.
     */
    @Test
    void aPushedListShowsUpInTheLedgerEndpointWithItsNumbers() throws Exception {
        AgentId id = enroll("web-list");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "app.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/listed.jar"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/agents/" + id + "/transfers").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].state").value("COMPLETED"))
                .andExpect(jsonPath("$.records[0].direction").value("PUSH"))
                .andExpect(jsonPath("$.records[0].sizeBytes").value(CONTENT.length))
                .andExpect(jsonPath("$.records[0].bytesTransferred").value(CONTENT.length))
                .andExpect(jsonPath("$.records[0].pathDigest").value(Matchers.matchesPattern("[0-9a-f]{64}")))
                .andExpect(jsonPath("$.records[0].path").doesNotExist());
    }

    /**
     * Listing transfers is a read, and an observer reads: the rows carry a digest rather than a path, and
     * anyone who can already read the audit chain can follow the transfer id to the readable route.
     */
    @Test
    void anObserverMayReadWhatIsMovingAndNothingElse() throws Exception {
        AgentId id = enroll("web-list-observer");
        MockHttpSession observer = signInObserver();

        mvc.perform(get("/api/v1/agents/" + id + "/transfers").session(observer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records").isArray());

        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(observer)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "app.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/no.jar"))
                .andExpect(status().isForbidden());
    }

    @Test
    void anAnonymousTransferListIsChallengedAndALimitIsChecked() throws Exception {
        AgentId id = enroll("web-list-anon");

        mvc.perform(get("/api/v1/agents/" + id + "/transfers")).andExpect(status().isUnauthorized());

        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        mvc.perform(get("/api/v1/agents/" + id + "/transfers").session(owner).param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("size")));

        mvc.perform(get("/api/v1/agents/" + id + "/transfers").session(owner).param("size", "300"))
                .andExpect(status().isBadRequest());
    }

    /**
     * The resume parameter, and the order it is checked in. An id that is still in flight may not be resumed
     * into a second driver, and the refusal has to happen before the machine is touched — the point of the
     * ledger guard is that a caller cannot make the platform write somewhere by naming an id it does not own.
     * The same request then becomes a success once the row has ended, and the chain says that attempt was a
     * resumption of that id rather than a fresh transfer wearing it.
     */
    @Test
    void aResumeIsGuardedByTheLedgerBeforeItReachesTheAgent() throws Exception {
        AgentId id = enroll("web-resume-guard");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String transferId = inFlightTransfer(id, "deploy/resume.jar");
        pushGateway.failure = new FileTransferRejectedException(ErrorCode.CONFLICT, "still running");

        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "resume.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/resume.jar")
                        .param("transferId", transferId))
                .andExpect(status().isConflict());
        assertThat(pushGateway.requests).isEmpty();
        pushGateway.failure = null;

        // the attempt ends, so the same id is now resumable
        ledger.finished(
                TenantId.STANDALONE,
                transferId,
                TransferLedger.State.FAILED,
                0,
                null,
                "the cut link in the test above",
                Instant.now());
        int mark = transfers().size();

        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "resume.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/resume.jar")
                        .param("transferId", transferId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transferId").value(transferId));

        assertThat(pushGateway.requests).hasSize(1);
        assertThat(transfers().subList(mark, transfers().size()))
                .extracting(entry -> entry.event().detail())
                .anySatisfy(detail -> Assertions.assertThat(detail).contains("resumed=" + transferId));
        assertThat(ledger.find(TenantId.STANDALONE, transferId).orElseThrow().state())
                .isEqualTo(TransferLedger.State.COMPLETED);
    }

    /** An id nobody owns must not reach a machine at all, and must not be distinguishable from "absent". */
    @Test
    void aResumeNamingSomebodyElsesTransferReachesNoMachine() throws Exception {
        AgentId id = enroll("web-resume-stranger");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        AgentId elsewhere = enroll("web-resume-owner");
        String transferId = inFlightTransfer(elsewhere, "deploy/other.jar");

        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "other.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/other.jar")
                        .param("transferId", transferId))
                .andExpect(status().isNotFound());

        // an id we cannot resolve may not touch a machine at all
        assertThat(pushGateway.requests).isEmpty();

        // The same answer for an id longer than the column it would have been written into. The resume path
        // takes the id from the query string, so this is the one way a caller can put arbitrary text where a
        // transfer id belongs; the ledger refuses it as unknown before anything is inserted, which is what
        // keeps file_transfer.transfer_id (VARCHAR(64)) from ever being handed an over-long value. Measured
        // against real MySQL for the write side: a value that did reach an insert was refused outright.
        int eventsBefore = transfers().size();
        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "other.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/too-long.jar")
                        .param("transferId", "t".repeat(200)))
                .andExpect(status().isNotFound());
        assertThat(pushGateway.requests).isEmpty();
        assertThat(transfers()).hasSize(eventsBefore);
    }

    /**
     * Unknown machine, empty answer — not a 404. The ledger has no opinion about whether an id is real, and
     * an endpoint that revealed the difference would answer the question the fleet API is careful not to.
     */
    @Test
    void aMachineWithNoHistoryAnswersWithAnEmptyListNotAExistenceProof() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(get("/api/v1/agents/" + UUID.randomUUID() + "/transfers").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records").isArray())
                .andExpect(jsonPath("$.records").isEmpty());
    }

    /**
     * Cancel through the assembled application, with the ledger holding a row that says {@code IN_FLIGHT}.
     *
     * <p>What this proves and a unit test cannot: the 202 is answered while the row is still in flight. The
     * cancel is an instruction that left, not a transfer that ended — the terminal event belongs to the thread
     * that was driving it, and a row closed by the requester would report bytes as stopped when they had only
     * been asked to stop.
     */
    @Test
    void aCancelGoesToTheAgentAndLeavesTheRequestOnTheChain() throws Exception {
        AgentId id = enroll("web-cancel");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String transferId = inFlightTransfer(id, "deploy/cancel-me.jar");
        int mark = transfers().size();

        mvc.perform(delete("/api/v1/agents/" + id + "/transfers/" + transferId)
                        .session(owner)
                        .with(csrf())
                        .param("reason", "wrong host"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.transferId").value(transferId))
                .andExpect(jsonPath("$.outcome").value("cancelling"));

        assertThat(control.requests).containsExactly(new CancelCall(id, transferId, "wrong host"));
        List<AuditChainEntry> events = transfers().subList(mark, transfers().size());
        assertThat(events).extracting(entry -> entry.event().action()).containsExactly(CancelTransferUseCase.ACTION);
        assertThat(events.getFirst().event().target()).isEqualTo("file/" + transferId);
        assertThat(events.getFirst().event().detail()).contains("agent=" + id, "reason=wrong host");
        assertThat(ledger.find(TenantId.STANDALONE, transferId).orElseThrow().state())
                .isEqualTo(TransferLedger.State.IN_FLIGHT);
    }

    /**
     * A DELETE is a write, so CSRF is in front of it: a page that loaded in the operator's browser does not
     * get to stop other people's transfers by making a request that looks like it came from them.
     */
    @Test
    void aCancelWithoutACsrfTokenNeverReachesTheAgent() throws Exception {
        AgentId id = enroll("web-cancel-csrf");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String transferId = inFlightTransfer(id, "deploy/untouchable.jar");
        int mark = transfers().size();

        mvc.perform(delete("/api/v1/agents/" + id + "/transfers/" + transferId).session(owner))
                .andExpect(status().isForbidden());

        assertThat(control.requests).isEmpty();
        assertThat(transfers()).hasSize(mark);
        assertThat(ledger.find(TenantId.STANDALONE, transferId).orElseThrow().state())
                .isEqualTo(TransferLedger.State.IN_FLIGHT);
    }

    @Test
    void anObserverCannotCancelATransferItCanSee() throws Exception {
        AgentId id = enroll("web-cancel-observer");
        MockHttpSession observer = signInObserver();
        String transferId = inFlightTransfer(id, "deploy/not-yours-to-stop.jar");
        int mark = transfers().size();

        mvc.perform(delete("/api/v1/agents/" + id + "/transfers/" + transferId)
                        .session(observer)
                        .with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("CANCEL_TRANSFER")));

        assertThat(control.requests).isEmpty();
        assertThat(transfers()).hasSize(mark);
    }

    /**
     * The refusal is 409 and not 400 because the caller's request was fine: it is the transfer that is in the
     * wrong state, and the answer they need is "it already ended", which a 400 would blur into a typo.
     */
    @Test
    void aCancelOfATransferThatAlreadyEndedIsAConflict() throws Exception {
        AgentId id = enroll("web-cancel-ended");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String transferId = inFlightTransfer(id, "deploy/already-home.jar");
        assertTrue(ledger.finished(
                TenantId.STANDALONE,
                transferId,
                TransferLedger.State.COMPLETED,
                CONTENT.length,
                new TransferLedger.Verified(CONTENT.length, sha256Hex(CONTENT)),
                "outcome=ok",
                Instant.now()));
        int mark = transfers().size();

        mvc.perform(delete("/api/v1/agents/" + id + "/transfers/" + transferId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(containsString("COMPLETED")));

        assertThat(control.requests).isEmpty();
        assertThat(transfers()).hasSize(mark);
    }

    /**
     * Both not-founds answer alike, and the difference between them is not for a caller outside the tenant to
     * learn: "no such transfer" and "not on that machine" are one answer here, because the second one tells a
     * prober that the id exists somewhere else.
     */
    @Test
    void aCancelForATransferThisTenantDoesNotHaveIsNotFound() throws Exception {
        AgentId id = enroll("web-cancel-absent");
        AgentId other = enroll("web-cancel-absent-other");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String transferId = inFlightTransfer(id, "deploy/mine.jar");
        int mark = transfers().size();

        mvc.perform(delete("/api/v1/agents/" + other + "/transfers/" + transferId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value(containsString("for that agent")));

        mvc.perform(delete("/api/v1/agents/" + id + "/transfers/" + UUID.randomUUID())
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value(containsString("known to this tenant")));

        assertThat(control.requests).isEmpty();
        assertThat(transfers()).hasSize(mark);
    }

    /**
     * The ordering here is a decision, not an accident: the instruction is on the chain, and on the row, before
     * anybody's machine is touched — so a cancel the transport then refuses still leaves somebody attributable
     * for the attempt, and the decision is not lost with the failed send.
     */
    @Test
    void aCancelTheAgentRefusesIsStillAttributable() throws Exception {
        AgentId id = enroll("web-cancel-refused");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String transferId = inFlightTransfer(id, "deploy/other-instance.jar");
        control.failure = new AgentUnreachableException("agent closed before the cancel could be sent");
        int mark = transfers().size();

        mvc.perform(delete("/api/v1/agents/" + id + "/transfers/" + transferId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isServiceUnavailable());

        List<AuditChainEntry> events = transfers().subList(mark, transfers().size());
        assertThat(events).extracting(entry -> entry.event().action()).containsExactly(CancelTransferUseCase.ACTION);
        assertThat(ledger.find(TenantId.STANDALONE, transferId).orElseThrow().state())
                .isEqualTo(TransferLedger.State.IN_FLIGHT);
        assertThat(ledger.cancelRequested(TenantId.STANDALONE, transferId)).isPresent();
    }

    /**
     * The cluster case this endpoint used to answer with a 404: the operator's request landed on an instance
     * that holds no socket for that agent, so it cannot send anything. It is not failing, and it is not
     * silently pretending to have stopped the transfer either — the decision goes on the row, where the
     * instance that IS driving it reads it, and the answer says 202 "recorded" rather than 200 "stopped".
     */
    @Test
    void aCancelLandedOnTheWrongInstanceIsRecordedForTheOneThatHoldsTheSocket() throws Exception {
        AgentId id = enroll("web-cancel_elsewhere");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String transferId = inFlightTransfer(id, "deploy/sibling-drives-it.jar");
        control.notified = false;
        int mark = transfers().size();

        mvc.perform(delete("/api/v1/agents/" + id + "/transfers/" + transferId)
                        .session(owner)
                        .with(csrf())
                        .param("reason", "the deploy is wrong"))
                .andExpect(status().isAccepted());

        assertThat(transfers().subList(mark, transfers().size()))
                .extracting(entry -> entry.event().action())
                .containsExactly(CancelTransferUseCase.ACTION);
        assertThat(ledger.cancelRequested(TenantId.STANDALONE, transferId)).contains("the deploy is wrong");
        // And the instruction is not a lie about the state: the transfer is still in flight until its own
        // driver reports otherwise.
        assertThat(ledger.find(TenantId.STANDALONE, transferId).orElseThrow().state())
                .isEqualTo(TransferLedger.State.IN_FLIGHT);
    }

    /**
     * Two refusal codes that used to leave as 400 and told the operator to fix a request there was nothing to
     * fix. The mapping table in `ApiExceptionHandler` is only worth having if each row is answered here: an
     * untested status is a status that quietly regresses back to the default.
     */
    @Test
    void aBusyAgentAndACancelledTransferAreNotTheCallersFault() throws Exception {
        AgentId id = enroll("web-statuses");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);

        pushGateway.failure =
                new FileTransferRejectedException(ErrorCode.RATE_LIMITED, "this agent already holds 4 transfers open");
        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "app.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/busy.jar"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").value(containsString("RATE_LIMITED")));

        pullGateway.failure = new FileTransferRejectedException(ErrorCode.CANCELLED, "wrong host");
        mvc.perform(get("/api/v1/agents/" + id + "/files/content")
                        .session(owner)
                        .param("rootId", "apps")
                        .param("path", "logs/gone.log"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(containsString("CANCELLED")));
    }

    /**
     * The row carries two stamps because they answer two different questions, and an operator reads them over
     * HTTP — so the difference has to survive the view. Cancel an in-flight transfer an hour after it opened
     * and the touch moves while the moment the bytes last reported does not; that second one is what the
     * monitoring page counts a stall against.
     */
    @Test
    void aCancelledRowStillShowsWhereItsBytesStopped() throws Exception {
        AgentId id = enroll("web-two-stamps");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String transferId = UUID.randomUUID().toString();
        Instant opened = Instant.now().minusSeconds(3_600);
        ledger.opened(TransferLedger.Transfer.beginning(
                transferId,
                TenantId.STANDALONE,
                id,
                FileDirection.PUSH,
                "apps",
                "deploy/stuck.jar",
                CONTENT.length,
                sha256Hex(CONTENT),
                opened));

        mvc.perform(delete("/api/v1/agents/" + id + "/transfers/" + transferId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isAccepted());

        String body = mvc.perform(get("/api/v1/agents/" + id + "/transfers").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].state").value("IN_FLIGHT"))
                .andReturn()
                .getResponse()
                .getContentAsString();

        long progressAt = ((Number) JsonPath.read(body, "$.records[0].progressAtEpochMillis")).longValue();
        long updatedAt = ((Number) JsonPath.read(body, "$.records[0].updatedAtEpochMillis")).longValue();
        // The row was opened with nothing reported, and nothing has been reported since — that is the whole
        // claim the progress stamp is allowed to make here. The touch stamp, which is the other question the
        // row answers, did move: an hour later an operator acted on it.
        assertThat(progressAt)
                .as("the stalled signal must not have moved: " + body)
                .isEqualTo(opened.toEpochMilli());
        assertThat(updatedAt).as("the row after a cancel: " + body).isGreaterThan(progressAt);
    }

    /**
     * The collector existed in the port, in both adapters and in the conformance suite — and no running code
     * ever called it, which made every "a row that old is no longer evidence" sentence a promise nothing kept.
     * This is that promise at the layer an operator reads, on the delivery's own SQLite: a row past the window
     * leaves the list once anybody starts a transfer, and a row inside it does not. Nothing sweeps when nobody
     * transfers, which is the same deliberate choice the upload spool made.
     */
    @Test
    void anAbandonedRowLeavesTheListWhenTheNextTransferStarts() throws Exception {
        AgentId id = enroll("web-collector");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        ledger.opened(TransferLedger.Transfer.beginning(
                "abandoned-old",
                TenantId.STANDALONE,
                id,
                FileDirection.PUSH,
                "apps",
                "deploy/last-week.jar",
                CONTENT.length,
                sha256Hex(CONTENT),
                Instant.now().minus(Duration.ofHours(6))));
        ledger.opened(TransferLedger.Transfer.beginning(
                "abandoned-recent",
                TenantId.STANDALONE,
                id,
                FileDirection.PUSH,
                "apps",
                "deploy/today.jar",
                CONTENT.length,
                sha256Hex(CONTENT),
                Instant.now().minus(Duration.ofMinutes(5))));

        mvc.perform(get("/api/v1/agents/" + id + "/transfers").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].transferId").value("abandoned-recent"))
                .andExpect(jsonPath("$.records[1].transferId").value("abandoned-old"));

        mvc.perform(multipart("/api/v1/agents/" + id + "/files")
                        .session(owner)
                        .with(csrf())
                        .file(new MockMultipartFile("file", "app.jar", null, CONTENT))
                        .param("rootId", "apps")
                        .param("path", "deploy/app.jar"))
                .andExpect(status().isOk());

        // The window is the transfer's own expiry — four hours by default — so the six-hour-old row is
        // retired by this start and the five-minute-old one survives it. The length is asserted first: without
        // it a wiring that handed over a year-long window would still pass, because the row that should have
        // been taken away would simply have moved one place down the list.
        mvc.perform(get("/api/v1/agents/" + id + "/transfers").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(2))
                .andExpect(jsonPath("$.records[0].state").value("COMPLETED"))
                .andExpect(jsonPath("$.records[1].transferId").value("abandoned-recent"))
                .andExpect(jsonPath("$.records[1].state").value("IN_FLIGHT"));
    }

    private String inFlightTransfer(AgentId id, String relativePath) {
        String transferId = UUID.randomUUID().toString();
        ledger.opened(TransferLedger.Transfer.beginning(
                transferId,
                TenantId.STANDALONE,
                id,
                FileDirection.PUSH,
                "apps",
                relativePath,
                CONTENT.length,
                sha256Hex(CONTENT),
                Instant.now()));
        return transferId;
    }

    private List<AuditChainEntry> transfers() {
        return audit.chainAfter(TenantId.STANDALONE, 0, 500).stream()
                .filter(entry -> entry.event().action().startsWith("file."))
                .toList();
    }

    private AgentId enroll(String name) {
        AgentId id = AgentId.random();
        Instant now = Instant.now();
        agents.save(new AgentRecord(
                id, TenantId.STANDALONE, name, "00" + name.hashCode() + "-key", "1.0.0", now, now, null));
        return id;
    }

    private MockHttpSession signInObserver() throws Exception {
        if (users.findByLogin("viewer").isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(),
                            "viewer",
                            "viewer",
                            hasher.hash("viewer-secret-long".toCharArray()),
                            Instant.now()),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    Instant.now());
        }
        return signIn("viewer", "viewer-secret-long");
    }

    private MockHttpSession signIn(String loginName, String password) throws Exception {
        return ContractBoundaryAuth.sessionFor(loginName);
    }

    private void assertUploadSpoolIsEmpty() throws IOException {
        Path uploads = SPOOL.resolve("uploads");
        if (Files.exists(uploads)) {
            try (var files = Files.list(uploads)) {
                assertThat(files.toList())
                        .as("nothing may stay in the upload spool")
                        .isEmpty();
            }
        }
    }

    private static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable on this JVM", e);
        }
    }

    private static void deleteTree(Path directory) throws IOException {
        if (Files.notExists(directory)) {
            return;
        }
        try (var walk = Files.walk(directory)) {
            List<Path> files = new ArrayList<>(walk.toList());
            files.sort(Comparator.reverseOrder());
            for (Path file : files) {
                Files.deleteIfExists(file);
            }
        }
    }

    /**
     * Records what the HTTP layer handed the port, including whether the upload had already become a file at
     * that moment — the assertion this endpoint exists to make.
     */
    static class RecordingPushGateway implements FilePushGateway {

        final List<FilePush> requests = new CopyOnWriteArrayList<>();
        final List<byte[]> delivered = new CopyOnWriteArrayList<>();
        RuntimeException failure;

        @Override
        public Pushed push(AgentRecord agent, FilePush push) {
            requests.add(push);
            if (failure != null) {
                throw failure;
            }
            try {
                byte[] bytes = Files.readAllBytes(push.source());
                delivered.add(bytes);
                return new Pushed(push.transferId(), bytes.length, OpaqueBytes.fromHex(sha256Hex(bytes)));
            } catch (IOException e) {
                throw new AgentUnreachableException("the spooled upload vanished", e);
            }
        }
    }

    /**
     * Plays the agent's side of a pull: it is the one that knows the bytes, so it declares the size and the
     * digest and publishes what it sent into the receiver's spool.
     */
    public static class RecordingBrowseGateway implements FileBrowseGateway {

        public List<FileEntry> entries = List.of();
        public boolean truncated = false;
        public FileBrowseGateway.Text text = new FileBrowseGateway.Text("", 0, false, false);

        @Override
        public List<FileEntry> roots(AgentRecord agent) {
            return entries;
        }

        @Override
        public FileBrowseGateway.Listing list(AgentRecord agent, String rootId, String path, int limit) {
            return new FileBrowseGateway.Listing(entries, truncated);
        }

        @Override
        public FileBrowseGateway.Text readText(AgentRecord agent, String rootId, String path, long offset, int limit) {
            return text;
        }
    }

    public static class RecordingPullGateway implements FilePullGateway {

        final List<FilePull> requests = new CopyOnWriteArrayList<>();
        public byte[] content = new byte[0];
        public RuntimeException failure;

        @Override
        public Pulled pull(AgentRecord agent, FilePull pull) {
            requests.add(pull);
            if (failure != null) {
                throw failure;
            }
            try {
                Files.createDirectories(pull.destination().getParent());
                Files.write(pull.destination(), content);
                return new Pulled(pull.destination(), content.length, OpaqueBytes.fromHex(sha256Hex(content)));
            } catch (IOException e) {
                throw new AgentUnreachableException("the spool could not be written", e);
            }
        }
    }

    /**
     * Records the instruction instead of delivering it: a real cancel needs the live session the agent would
     * hold, and that pairing is the contract test's job. What belongs to this test is the decision — who was
     * named, what was refused, and what reached the chain before anyone was told.
     */
    static class RecordingTransferControl implements FileTransferControl {

        final List<CancelCall> requests = new CopyOnWriteArrayList<>();
        public RuntimeException failure;

        /**
         * False is the cluster's ordinary answer: this instance holds no session for that transfer, so the
         * instruction it recorded is all it could do.
         */
        public boolean notified = true;

        @Override
        public boolean cancel(AgentRecord agent, String transferId, String reason) {
            requests.add(new CancelCall(agent.id(), transferId, reason));
            if (failure != null) {
                throw failure;
            }
            return notified;
        }
    }

    record CancelCall(AgentId agent, String transferId, String reason) {}
}
