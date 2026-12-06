package com.lightningpom.controlplane.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;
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
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.enroll.EnrollmentCode;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.ListRunningCommandsUseCase;
import com.lightningpom.core.usecase.RecordOperatorLoginUseCase;
import com.lightningpom.session.SessionPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.Assertions;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeAll;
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
import org.springframework.test.web.servlet.ResultMatcher;

/**
 * The HTTP surface over the seams the previous slices built: a session is opened by proving a
 * password, and what that session may do is decided by the use case it reaches, not by the URL.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret",
            "lightningpom.login.tenants[0].tenant=11111111-1111-1111-1111-111111111111",
            "lightningpom.login.tenants[0].display-name=Operations",
            "lightningpom.login.tenants[1].tenant=22222222-2222-2222-2222-222222222222",
            "lightningpom.login.tenants[1].display-name=Paused"
        })
class OperatorApiTest {

    /** Random per run: the file outlives the context, so a fixed name would carry the previous run's rows into this one. */
    private static final String DATABASE = "target/operator-api-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static final String ADMIN = "sre_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final String VIEWER = "viewer";
    private static final String VIEWER_SECRET = "viewer-secret-long";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private EnrollmentCodeStore codes;

    @Autowired
    private UserStore users;

    @Autowired
    private TenantStore tenants;

    @Autowired
    private PasswordHasher hasher;

    @Autowired
    private AuditRecorder audit;

    @Autowired
    private CommandAbortStore aborts;

    @Autowired
    private RunningCommandStore running;

    @Autowired
    private AgentStore agents;

    @BeforeAll
    static void startFromAnEmptyUserTable() throws IOException {
        Files.deleteIfExists(Path.of("target/operator-api-test.db"));
    }

    @Test
    void anAnonymousCallIsChallengedRatherThanRedirectedToALoginPage() throws Exception {
        mvc.perform(get("/api/v1/session")).andExpect(status().isUnauthorized());
    }

    @Test
    void loginTenantsArePublicConfiguredNamesWithSuspendedTenantsRemoved() throws Exception {
        TenantId paused = TenantId.parse("22222222-2222-2222-2222-222222222222");
        tenants.create(paused, "Paused", Instant.now());
        tenants.setStatus(paused, TenantStatus.SUSPENDED);

        mvc.perform(get("/api/v1/login/tenants"))
                .andExpect(status().isOk())
                // The deployment's own tenant leads the directory; the configured ACTIVE entry follows;
                // the suspended one is off the list entirely.
                .andExpect(jsonPath("$.tenants.length()").value(2))
                .andExpect(jsonPath("$.tenants[0].tenant").value(TenantId.STANDALONE.toString()))
                .andExpect(jsonPath("$.tenants[0].standalone").value(true))
                .andExpect(jsonPath("$.tenants[0].displayName").value(nullValue()))
                .andExpect(jsonPath("$.tenants[1].tenant").value("11111111-1111-1111-1111-111111111111"))
                .andExpect(jsonPath("$.tenants[1].displayName").value("Operations"));
    }

    @Test
    void aSignedInOwnerSeesItselfAndMintsACodeThatIsStoredOnlyAsADigest() throws Exception {
        MockHttpSession session = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(get("/api/v1/session").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").isString())
                .andExpect(jsonPath("$.tenant").value(TenantId.STANDALONE.toString()))
                .andExpect(jsonPath("$.roles[0]").value("OWNER"));

        MvcResult minted = mvc.perform(post("/api/v1/enrollment-codes")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentName\":\"web-01\",\"ttlSeconds\":300}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").isString())
                .andReturn();

        String secret = JsonPath.read(minted.getResponse().getContentAsString(), "$.code");
        String digest = EnrollmentCode.digestOf(secret);

        assertThat(codes.find(digest)).isPresent();
        assertThat(digest).isNotEqualTo(secret);
    }

    /**
     * The point of putting authorization in the use case: this request is fully authenticated, carries
     * a valid CSRF token and hits a URL the owner can hit. It is refused because the caller's role set
     * does not grant the action, and the 403 says which action was refused.
     */
    @Test
    void anAuthenticatedObserverIsRefusedThroughTheUseCaseAndNotTheUrl() throws Exception {
        MockHttpSession observer = signInObserver();

        mvc.perform(post("/api/v1/enrollment-codes")
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentName\":\"web-03\",\"ttlSeconds\":300}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("CREATE_ENROLLMENT_CODE")));
    }

    @Test
    void aWrongPasswordGivesOneMessageAndOpensNoSession() throws Exception {
        MockHttpSession session = new MockHttpSession();

        mvc.perform(post("/api/v1/login")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + ADMIN + "\",\"password\":\"not-the-secret\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("login or password is not correct"));

        mvc.perform(get("/api/v1/session").session(session)).andExpect(status().isUnauthorized());
    }

    /**
     * A tenant named in the login body is read before any credential lookup, and a malformed one is the
     * caller's mistake: the sentence every other id gets, and a 400 rather than the 500 an uncaught UUID parse
     * would answer with.
     */
    @Test
    void aLoginTenantThatIsNotAUuidIsRefusedSayingWhatWasExpected() throws Exception {
        mvc.perform(post("/api/v1/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + ADMIN + "\",\"password\":\"" + ADMIN_SECRET
                                + "\",\"tenant\":\"not-a-tenant-id\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("a tenant id has to be a UUID"))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void aPostWithoutACsrfTokenIsRefusedBeforeThePasswordIsRead() throws Exception {
        mvc.perform(post("/api/v1/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + ADMIN + "\",\"password\":\"" + ADMIN_SECRET + "\"}"))
                .andExpect(status().isForbidden());
    }

    /**
     * The handshake a client performs with no test-only help: read the token from the public endpoint,
     * then send it back under exactly the name that endpoint named. The token lives in the session, so
     * the two requests have to share one, which is also why an attacker's cross-site POST cannot
     * reproduce it.
     */
    @Test
    void theCsrfTokenEndpointCarriesAHandshakeThatOpensASession() throws Exception {
        MockHttpSession session = new MockHttpSession();

        MvcResult fetched = mvc.perform(get("/api/v1/csrf").session(session))
                .andExpect(status().isOk())
                .andReturn();

        String body = fetched.getResponse().getContentAsString();
        String token = JsonPath.read(body, "$.token");
        String headerName = JsonPath.read(body, "$.headerName");

        assertThat(token).isNotBlank();
        mvc.perform(get("/api/v1/session").session(session)).andExpect(status().isUnauthorized());

        mvc.perform(post("/api/v1/login")
                        .session(session)
                        .header(headerName, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + ADMIN + "\",\"password\":\"" + ADMIN_SECRET + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/session").session(session)).andExpect(status().isOk());
    }

    @Test
    void anEmptyArgumentVectorIsRefusedWithoutReachingAnAgent() throws Exception {
        MockHttpSession session = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(post("/api/v1/agents/" + UUID.randomUUID() + "/commands")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"argv\":[],\"timeoutMillis\":1000}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("argv")));
    }

    /**
     * The route that runs a command on somebody else's machine had no test asking whether a read-only
     * account may use it.
     *
     * <p>This is not a tidy-up. Measured by deleting {@code DispatchCommandUseCase}'s own permission check
     * and running the whole suite in both delivery profiles: <em>nothing</em> failed. The single existing
     * request to this route sends a random agent id, so it is refused because the machine is not there and
     * never reaches the question of who may have sent it. The grant matrix cannot cover this either — it
     * tests the authorizer, not whether a route consults it.
     *
     * <p>So the machine here is enrolled on purpose: a refusal is then only explicable by the caller's role,
     * and the body has to name the action that role lacks. Nothing is recorded, because an authorized
     * dispatch appends to the chain before the socket is touched.
     */
    /**
     * The abort route asks the same question the dispatch route does, and it has to ask it before anything
     * reaches a machine: an observer may watch a command, not stop one. The chain must not move either - the
     * event records an instruction somebody was asked to carry, and here nobody was asked at all.
     */
    @Test
    void aReadOnlyAccountCannotAbortACommand() throws Exception {
        AgentId id = enrollAgent("web-abort-guard");
        MockHttpSession observer = signInObserver();
        int recorded = audit.chainAfter(TenantId.STANDALONE, 0, 500).size();

        mvc.perform(post("/api/v1/agents/" + id + "/commands/c-any/abort")
                        .session(observer)
                        .with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("ABORT_COMMAND")));

        assertThat(audit.chainAfter(TenantId.STANDALONE, 0, 500)).hasSize(recorded);
    }

    /**
     * The semantics {@code T104} decided, replacing the 503 this case used to pin. An enrolled machine with no
     * session here is not unreachable for an abort: another instance may hold its socket, and this one cannot
     * see that either way. So the answer is 202 with an outcome that says "recorded" - the request is durable
     * and will go out on that machine's next beat - and not a claim about a process that stopped.
     *
     * <p>The row is read back from the inbox rather than trusted from the answer, because the two are different
     * claims: one is what the caller was told, the other is what the next instance will actually find.
     */
    @Test
    void abortingOnAMachineNobodyHoldsHereFilesTheInstructionInsteadOfRefusing() throws Exception {
        AgentId id = enrollAgent("web-abort-offline");
        MockHttpSession session = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(post("/api/v1/agents/" + id + "/commands/c-offline/abort")
                        .session(session)
                        .with(csrf()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.outcome").value("recorded"));

        assertThat(aborts.find(TenantId.STANDALONE, "c-offline")).isPresent();
    }

    /**
     * A 202 {@code recorded} answer says the request was filed, not that it reached the machine. The read
     * that lets an operator ask again must name the pending instruction without claiming delivery, and it
     * must not carry the free-form reason back out of the store.
     */
    @Test
    void aFiledInstructionIsReadableWithoutClaimingItWasDelivered() throws Exception {
        AgentId id = enrollAgent("web-filed-read");
        MockHttpSession session = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(post("/api/v1/agents/" + id + "/commands/c-filed/abort")
                        .session(session)
                        .with(csrf()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.outcome").value("recorded"));

        mvc.perform(get("/api/v1/agents/" + id + "/commands/c-filed/instruction")
                        .session(session)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commandId").value("c-filed"))
                .andExpect(jsonPath("$.state").value("PENDING"))
                .andExpect(jsonPath("$.requestedAtEpochMillis").exists())
                .andExpect(jsonPath("$.expiresAtEpochMillis").exists())
                .andExpect(jsonPath("$.stateAtEpochMillis").exists())
                .andExpect(jsonPath("$.pending").doesNotExist())
                .andExpect(jsonPath("$.reason").doesNotExist());
    }

    /** The store keys by command id alone, so the agent filter is the thing that stops this read becoming a probe. */
    @Test
    void anInstructionFiledForAnotherMachineIsNotVisibleThroughThisOne() throws Exception {
        AgentId filedFor = enrollAgent("web-filed-for");
        AgentId other = enrollAgent("web-filed-other");
        MockHttpSession session = signIn(ADMIN, ADMIN_SECRET);
        aborts.request(TenantId.STANDALONE, filedFor, "c-scoped", "a reason", Instant.now());

        mvc.perform(get("/api/v1/agents/" + other + "/commands/c-scoped/instruction")
                        .session(session)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("ABSENT"))
                .andExpect(jsonPath("$.requestedAtEpochMillis").value(nullValue()));
    }

    /**
     * An absent instruction is still a 200 with a state, not a 404, so the route cannot be used to probe for an
     * id belonging to another agent or tenant. What it no longer does is answer the same thing for a stop that
     * landed and a stop that expired: those are states now, and ABSENT is the fourth answer.
     */
    @Test
    void aMonitoringAccountCanAskWhatBecameOfAnInstruction() throws Exception {
        AgentId id = enrollAgent("web-filed-observer");
        MockHttpSession observer = signInObserver();

        mvc.perform(get("/api/v1/agents/" + id + "/commands/c-absent/instruction")
                        .session(observer)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("ABSENT"))
                .andExpect(jsonPath("$.commandId").value("c-absent"));
    }

    /**
     * The three answers this read exists to tell apart, asked over the wire. Before the trace was kept, a
     * delivered stop and an expired one were the same absence and an operator could not tell whether the
     * machine had been told. The delivery itself is witnessed on the session path; here it is the answer that
     * is under test, so the state is set through the port and read back through HTTP.
     */
    @Test
    void theInstructionReadSeparatesDeliveredFromExpiredFromNeverFiled() throws Exception {
        AgentId id = enrollAgent("web-filed-states");
        MockHttpSession session = signIn(ADMIN, ADMIN_SECRET);
        Instant now = Instant.now();
        aborts.request(TenantId.STANDALONE, id, "c-delivered", "stop", now);
        aborts.markDelivered(TenantId.STANDALONE, "c-delivered", now.plusSeconds(5));
        aborts.request(
                TenantId.STANDALONE,
                id,
                "c-expired",
                "stop",
                now.minus(CommandAbortStore.INSTRUCTION_KEEP).minusSeconds(60));
        aborts.collect(now, CommandAbortStore.INSTRUCTION_KEEP);

        mvc.perform(get("/api/v1/agents/" + id + "/commands/c-delivered/instruction")
                        .session(session)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("DELIVERED"))
                .andExpect(jsonPath("$.stateAtEpochMillis").exists());

        mvc.perform(get("/api/v1/agents/" + id + "/commands/c-expired/instruction")
                        .session(session)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("EXPIRED"));

        mvc.perform(get("/api/v1/agents/" + id + "/commands/c-never/instruction")
                        .session(session)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("ABSENT"));
    }

    /**
     * The read surface {@code T105} exists for: an operator has to be able to name a command to stop it, and
     * the monitoring role is allowed to see that much. The assertion that matters is what is NOT in the answer -
     * a command line would name paths and hosts on a customer machine, and this list is readable by an account
     * that runs nothing.
     */
    @Test
    void aMonitoringAccountCanSeeWhichCommandsAMachineReportsAndNothingMore() throws Exception {
        AgentId id = enrollAgent("web-running-read");
        MockHttpSession observer = signInObserver();
        running.report(TenantId.STANDALONE, id, List.of("c-visible"), Instant.now());

        mvc.perform(get("/api/v1/agents/" + id + "/commands").session(observer).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commands[0].commandId").value("c-visible"))
                .andExpect(jsonPath("$.commands[0].agentId").value(id.toString()))
                .andExpect(jsonPath("$.commands[0].firstReportedAtEpochMillis").exists())
                .andExpect(jsonPath("$.commands[0].argv").doesNotExist())
                .andExpect(jsonPath("$.commands[0].workingDirectory").doesNotExist())
                .andExpect(jsonPath("$.observedAtEpochMillis").exists())
                .andExpect(jsonPath("$.heartbeatIntervalMillis").isNumber());
    }

    /**
     * The empty answer, and what it is allowed to mean. A machine nobody holds here has no rows, and this
     * endpoint must not turn that into a 404 (a probe for whether an id is real, which is the same reason
     * transfers answer empty) nor into a claim that the box is idle.
     */
    @Test
    void anUnknownAgentAnswersTheRunningListWithNothingRatherThanANoOpinionNotFound() throws Exception {
        MockHttpSession observer = signInObserver();

        mvc.perform(get("/api/v1/agents/" + UUID.randomUUID() + "/commands")
                        .session(observer)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commands").isArray())
                .andExpect(jsonPath("$.commands").isEmpty())
                .andExpect(jsonPath("$.observedAtEpochMillis").exists());
    }

    /**
     * The same limit as dispatch, kept: an instruction that cannot fit the row's id column is the caller's to
     * fix, and 400 is what says so. Filing it anyway would hand the engine a truncation error and the operator
     * a request nobody can honour.
     */
    @Test
    void anAbortIdTooLongToBeFiledIsRefusedByName() throws Exception {
        AgentId id = enrollAgent("web-abort-longid");
        MockHttpSession session = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(post("/api/v1/agents/" + id + "/commands/" + "c".repeat(100) + "/abort")
                        .session(session)
                        .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("INVALID_REQUEST")));
    }

    @Test
    void aReadOnlyAccountCannotRunACommandOnAMachine() throws Exception {
        AgentId id = enrollAgent("web-command-guard");
        MockHttpSession observer = signInObserver();
        int recorded = audit.chainAfter(TenantId.STANDALONE, 0, 500).size();

        mvc.perform(post("/api/v1/agents/" + id + "/commands")
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"argv\":[\"echo\",\"hi\"],\"timeoutMillis\":1000}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("DISPATCH_COMMAND")));

        assertThat(audit.chainAfter(TenantId.STANDALONE, 0, 500)).hasSize(recorded);
    }

    /**
     * The agent's own endpoint has no operator session to present, so the filter chain must let the
     * handshake through to the websocket layer. The 400 is the handshake handler refusing a request
     * with no Upgrade headers: reaching that refusal is the proof. A 401 or 403 here would mean the
     * security chain had swallowed the agent transport, which is what the end-to-end slice depends on.
     */
    @Test
    void theAgentSessionPathCarriesNoOperatorChallenge() throws Exception {
        mvc.perform(get(SessionPaths.AGENT_SESSION)).andExpect(status().isBadRequest());
    }

    /**
     * The lockout is keyed by source and name together, and a blocked source is refused with the same
     * answer it got while it was still allowed to try. Costs about ten Argon2 derivations, which is the
     * point: the eleventh attempt is refused before any derivation happens. Per-key isolation itself is
     * asserted by the throttle conformance suite; what this proves is that locking one guessed name out
     * does not lock the real operators out of the same box.
     */
    @Test
    void reachingTheFailureLimitBlocksThatNameWithoutBlockingTheFleet() throws Exception {
        String blocked = "throttled";
        String secret = "throttled-secret-long";
        users.save(
                UserAccount.local(
                        UUID.randomUUID(), blocked, blocked, hasher.hash(secret.toCharArray()), Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OPERATOR),
                Instant.now());

        for (int i = 0; i < LoginThrottle.MAX_FAILURES; i++) {
            signInExpecting(blocked, "wrong-" + i, status().isUnauthorized());
        }

        signInExpecting(blocked, secret, status().isUnauthorized());
        signInExpecting(blocked, secret, status().isUnauthorized());

        MockHttpSession unaffected = signIn(ADMIN, ADMIN_SECRET);
        mvc.perform(get("/api/v1/session").session(unaffected)).andExpect(status().isOk());
    }

    @Test
    void aSuccessfulSignInIsChainedAndAFailedOneIsNot() throws Exception {
        List<AuditChainEntry> before = loginEvents();

        signIn(ADMIN, ADMIN_SECRET);

        List<AuditChainEntry> afterSuccess = loginEvents();
        assertThat(afterSuccess).hasSize(before.size() + 1);

        signInExpecting("whoever", "guess-1", status().isUnauthorized());
        signInExpecting("whoever", "guess-2", status().isUnauthorized());

        assertThat(loginEvents())
                .as("a failed attempt has no verified caller to attribute")
                .hasSize(before.size() + 1);

        AuditChainEntry entry = afterSuccess.getLast();
        assertThat(entry.event().action()).isEqualTo(RecordOperatorLoginUseCase.ACTION);
        assertThat(entry.event().detail()).contains("source=127.0.0.1");
        assertThat(AuditChain.firstViolation(audit.chainAfter(TenantId.STANDALONE, 0, 500)))
                .isEmpty();
    }

    /**
     * Revocation and audit reads go through the same entry points an operator's UI would use, so the
     * grant table is exercised over HTTP rather than only in a unit test.
     */
    @Test
    void anOwnerSeesTheFleetRevokesAMachineAndTheTrailRecordsIt() throws Exception {
        AgentId id = enrollAgent("web-01");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(get("/api/v1/agents").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.name == 'web-01')].revokedAtEpochMillis")
                        .value(hasItem(nullValue())));

        mvc.perform(delete("/api/v1/agents/" + id).session(owner).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revokedAtEpochMillis").isNumber())
                .andExpect(jsonPath("$.name").value("web-01"));

        mvc.perform(get("/api/v1/audit").session(owner).param("limit", "200"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intact").value(true))
                .andExpect(jsonPath("$.entries[?(@.action == 'agent.revoke')]").isNotEmpty())
                .andExpect(
                        jsonPath("$.entries[?(@.action == 'identity.login')]").isNotEmpty());

        assertThat(agents.findById(TenantId.STANDALONE, id).orElseThrow().isRevoked())
                .isTrue();

        mvc.perform(get("/api/v1/audit/health").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intact").value(true))
                .andExpect(jsonPath("$.complete").value(true))
                .andExpect(jsonPath("$.events").value(Matchers.greaterThan(1)));
    }

    /**
     * The roster names each machine's key by a digest, not by the key itself. The public key is the machine's
     * identity - the unique index is on it and the handshake compares it - and no operator screen uses the whole
     * value; a fingerprint is enough to compare out of band, so the whole value is not part of the answer.
     *
     * <p>The expected value is computed here with the JDK rather than by calling the controller's own helper: a
     * test that asks the implementation for its expectation would stay green with the format wrong. Both answers
     * that carry an AgentView are checked, because a field removed from the list and left on the revocation answer
     * is a field still on the wire.
     */
    @Test
    void theFleetNamesAPublicKeyOnlyByItsFingerprint() throws Exception {
        String publicKey = "ab".repeat(16) + UUID.randomUUID().toString().replace("-", "");
        Instant now = Instant.now();
        AgentId id = AgentId.random();
        agents.save(new AgentRecord(id, TenantId.STANDALONE, "web-fingerprint", publicKey, "1.0.0", now, now, null));
        String expected = "SHA-256:"
                + Base64.getEncoder()
                        .withoutPadding()
                        .encodeToString(MessageDigest.getInstance("SHA-256")
                                .digest(publicKey.getBytes(StandardCharsets.UTF_8)));
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);

        MvcResult roster = mvc.perform(get("/api/v1/agents").session(owner))
                .andExpect(status().isOk())
                .andReturn();
        String rosterBody = roster.getResponse().getContentAsString();
        assertThat(rosterBody).as("the raw public key is still on the wire").doesNotContain(publicKey);
        List<Map<String, Object>> rows = JsonPath.read(rosterBody, "$.records[?(@.name == 'web-fingerprint')]");
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst())
                .containsEntry("publicKeyFingerprint", expected)
                .doesNotContainKey("publicKey");

        MvcResult revoked = mvc.perform(
                        delete("/api/v1/agents/" + id).session(owner).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        String revokedBody = revoked.getResponse().getContentAsString();
        assertThat(revokedBody)
                .as("the raw public key is still on the revocation answer")
                .doesNotContain(publicKey);
        Map<String, Object> row = JsonPath.read(revokedBody, "$");
        assertThat(row).containsEntry("publicKeyFingerprint", expected).doesNotContainKey("publicKey");
    }

    @Test
    void anObserverReadsTheChainButCannotRevoke() throws Exception {
        AgentId id = enrollAgent("web-02");
        MockHttpSession observer = signInObserver();

        mvc.perform(get("/api/v1/audit").session(observer).param("limit", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entries").isArray());

        // The other direction is the same rows, so it is the same permission — a new route is exactly where a
        // grant table quietly becomes owner-only if nobody says otherwise.
        mvc.perform(get("/api/v1/audit/tail").session(observer).param("limit", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entries").isArray())
                .andExpect(jsonPath("$.intact").value(true));

        mvc.perform(delete("/api/v1/agents/" + id).session(observer).with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("REVOKE_AGENT")));

        assertThat(agents.findById(TenantId.STANDALONE, id).orElseThrow().isRevoked())
                .isFalse();
    }

    /**
     * Why the route exists: {@code /api/v1/audit} only walks forward, so "what is the newest record here" costs
     * one request per page before it on a tenant with history.
     *
     * <p>The expectations are read off the store rather than written as literals, because this class shares one
     * SQLite file and its chain grows with every test that ran before — an absolute sequence number here would
     * be a green test that only passes in the order it happens to run in.
     */
    @Test
    void theNewestPageOfTheChainIsOneRequestAway() throws Exception {
        AgentId id = enrollAgent("web-tail");
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        mvc.perform(delete("/api/v1/agents/" + id).session(owner).with(csrf())).andExpect(status().isOk());

        List<AuditChainEntry> whole = audit.chainAfter(TenantId.STANDALONE, 0, 500);
        int newest = (int) whole.getLast().seq();
        int thirdFromTop = (int) whole.get(whole.size() - 3).seq();

        mvc.perform(get("/api/v1/audit/tail").session(owner).param("limit", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intact").value(true))
                .andExpect(jsonPath("$.hasOlder").value(true))
                .andExpect(jsonPath("$.entries", Matchers.hasSize(3)))
                // the event this test just caused is the first row the operator sees
                .andExpect(jsonPath("$.entries[0].action").value("agent.revoke"))
                .andExpect(jsonPath("$.entries[0].seq").value(newest))
                .andExpect(jsonPath("$.entries[2].seq").value(thirdFromTop));

        mvc.perform(get("/api/v1/audit/tail")
                        .session(owner)
                        .param("beforeSeq", String.valueOf(thirdFromTop))
                        .param("limit", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intact").value(true))
                // the cursor points backwards and excludes the row it names
                .andExpect(jsonPath("$.entries[0].seq").value(thirdFromTop - 1));

        mvc.perform(get("/api/v1/audit/tail").session(owner).param("limit", "500"))
                .andExpect(status().isOk())
                // a page that reached the genesis still verifies, anchor or no anchor
                .andExpect(jsonPath("$.intact").value(true))
                // and it says there is nothing older because it looked for the row below and did not find one
                .andExpect(jsonPath("$.hasOlder").value(false));
    }

    /**
     * Two empty lists that mean different things. Before the advertisement was persisted the read could not
     * tell a machine that promised a report and is idle from one that never promised anything, and the
     * controller's javadoc said so rather than guessing. Both answers are empty here on purpose: the flag is
     * the only thing that distinguishes them, so a view that dropped it would pass every other assertion.
     */
    @Test
    void anEmptyRunningListSaysWhetherTheMachineEverPromisedAReport() throws Exception {
        AgentId quiet = enrollAgent("web-never-promised");
        AgentId reporting = enrollAgent("web-promised");
        MockHttpSession observer = signInObserver();
        agents.markRunningCommandsAdvertised(TenantId.STANDALONE, reporting);

        mvc.perform(get("/api/v1/agents/" + quiet + "/commands")
                        .session(observer)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commands").isEmpty())
                .andExpect(jsonPath("$.runningCommandsAdvertised").value(false));

        mvc.perform(get("/api/v1/agents/" + reporting + "/commands")
                        .session(observer)
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commands").isEmpty())
                .andExpect(jsonPath("$.runningCommandsAdvertised").value(true));
    }

    /**
     * The running list is a screen, not an export: the page ceiling is the same one the transfer read has always
     * enforced, the refusal is the ordinary 400, and the ceiling itself stays a valid page.
     */
    @Test
    void theRunningListRefusesAPageWiderThanItsCeiling() throws Exception {
        AgentId id = enrollAgent("web-page-ceiling");
        MockHttpSession observer = signInObserver();
        int ceiling = ListRunningCommandsUseCase.MAX_PAGE;
        String expected = "limit must be between 1 and " + ceiling + ", got " + (ceiling + 1);

        mvc.perform(get("/api/v1/agents/" + id + "/commands")
                        .session(observer)
                        .with(csrf())
                        .param("limit", String.valueOf(ceiling + 1)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(expected))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        mvc.perform(get("/api/v1/agents/" + id + "/commands")
                        .session(observer)
                        .with(csrf())
                        .param("limit", String.valueOf(ceiling)))
                .andExpect(status().isOk());
    }

    /**
     * Both command reads are meant to be repeated - the console polls the running list every five seconds while
     * work is in flight - so "reads do not enter the chain" needs its own witness here, not only on the monitor
     * route. It is armed the same way: a real write between the samples has to move the head, or "unchanged"
     * would only mean the instrument cannot see a change.
     */
    @Test
    void pollingTheCommandReadsBurnsNoChainSequence() throws Exception {
        AgentId id = enrollAgent("web-read-nochain");
        MockHttpSession observer = signInObserver();
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        running.report(TenantId.STANDALONE, id, List.of("c-polled"), Instant.now());
        long before = newestChainSeq();

        for (int pass = 0; pass < 3; pass++) {
            mvc.perform(get("/api/v1/agents/" + id + "/commands")
                            .session(observer)
                            .with(csrf()))
                    .andExpect(status().isOk());
            mvc.perform(get("/api/v1/agents/" + id + "/commands/c-polled/instruction")
                            .session(observer)
                            .with(csrf()))
                    .andExpect(status().isOk());
        }
        Assertions.assertThat(newestChainSeq())
                .as("six reads on the two command surfaces and the chain head has not moved")
                .isEqualTo(before);

        mvc.perform(post("/api/v1/agents/" + id + "/commands/c-polled/abort")
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isAccepted());
        Assertions.assertThat(newestChainSeq())
                .as("the instrument is armed: a real write between the samples does move the head")
                .isGreaterThan(before);
    }

    private long newestChainSeq() {
        List<AuditChainEntry> whole = audit.chainAfter(TenantId.STANDALONE, 0, 500);
        return whole.getLast().seq();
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

    private List<AuditChainEntry> loginEvents() {
        return audit.chainAfter(TenantId.STANDALONE, 0, 500).stream()
                .filter(entry ->
                        RecordOperatorLoginUseCase.ACTION.equals(entry.event().action()))
                .toList();
    }

    private void signInExpecting(String loginName, String password, ResultMatcher expected) throws Exception {
        mvc.perform(post("/api/v1/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + loginName + "\",\"password\":\"" + password + "\"}"))
                .andExpect(expected);
    }

    @Test
    void loggingOutAnswersNoContentInsteadOfRedirecting() throws Exception {
        MockHttpSession session = signIn(ADMIN, ADMIN_SECRET);

        MvcResult answer = mvc.perform(post("/api/v1/logout").session(session).with(csrf()))
                .andExpect(status().isNoContent())
                .andReturn();

        assertThat(answer.getResponse().getContentAsString()).isEmpty();
    }

    /**
     * The registry's two ends: a successful sign-in is listed, and logout removes the row before the session is
     * invalidated. The login names are unique per run because this class shares one SQLite file.
     */
    @Test
    void aSignInAppearsInTheOnlineListAndLogoutRemovesIt() throws Exception {
        String login = "session_owner_" + UUID.randomUUID().toString().replace("-", "");
        String secret = "session-owner-secret";
        users.save(
                UserAccount.local(
                        UUID.randomUUID(), login, "Session Owner", hasher.hash(secret.toCharArray()), Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OWNER),
                Instant.now());
        MockHttpSession owner = signIn(login, secret);
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(get("/api/v1/sessions").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.loginName == '" + login + "')].id")
                        .isNotEmpty())
                .andExpect(jsonPath("$.records[0].sessionDigest").doesNotExist())
                .andExpect(jsonPath("$.records[0].token").doesNotExist());

        mvc.perform(post("/api/v1/logout").session(owner).with(csrf())).andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/sessions").session(admin))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.records[?(@.loginName == '" + login + "')]").isEmpty());
    }

    @Test
    void aDisabledMemberIsRefusedOnItsNextRequestAndCanSignInAgainAfterReinstatement() throws Exception {
        String login = "disabled_member_" + UUID.randomUUID().toString().replace("-", "");
        String secret = "disabled-member-secret";
        UUID person = UUID.randomUUID();
        users.save(
                UserAccount.local(person, login, "Disabled Member", hasher.hash(secret.toCharArray()), Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OBSERVER),
                Instant.now());
        MockHttpSession member = signIn(login, secret);
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + person + "\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/session").session(member)).andExpect(status().isUnauthorized());

        mvc.perform(post("/api/v1/users/enable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + person + "\"}"))
                .andExpect(status().isNoContent());

        signIn(login, secret);
    }

    @Test
    void anOwnerEndsAnotherSessionAndThatBrowserIsRefused() throws Exception {
        String login = "evicted_owner_" + UUID.randomUUID().toString().replace("-", "");
        String secret = "evicted-owner-secret";
        users.save(
                UserAccount.local(
                        UUID.randomUUID(), login, "Evicted Owner", hasher.hash(secret.toCharArray()), Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OWNER),
                Instant.now());
        MockHttpSession target = signIn(login, secret);
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        String listing = mvc.perform(get("/api/v1/sessions").session(admin))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        List<Object> ids = JsonPath.read(listing, "$.records[?(@.loginName == '" + login + "')].id");
        assertThat(ids).hasSize(1);

        mvc.perform(delete("/api/v1/sessions/" + ids.getFirst()).session(admin).with(csrf()))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/session").session(target)).andExpect(status().isUnauthorized());
        signIn(login, secret);
    }

    /**
     * The design reason the session filter runs before AuthorizationFilter: an evicted browser must be able to
     * sign in again. Evicting and then presenting a <em>new</em> session would pass without exercising that, which
     * is what the old version of the test above did; this one keeps the browser.
     */
    @Test
    void anEvictedBrowserCanSignInAgainInTheSameSession() throws Exception {
        String login = "evicted_again_" + UUID.randomUUID().toString().replace("-", "");
        String secret = "evicted-again-secret";
        UUID person = UUID.randomUUID();
        users.save(
                UserAccount.local(person, login, "Evicted Again", hasher.hash(secret.toCharArray()), Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OWNER),
                Instant.now());
        MockHttpSession browser = signIn(login, secret);
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        String listing = mvc.perform(get("/api/v1/sessions").session(admin))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        List<Object> ids = JsonPath.read(listing, "$.records[?(@.loginName == '" + login + "')].id");
        mvc.perform(delete("/api/v1/sessions/" + ids.getFirst()).session(admin).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/session").session(browser)).andExpect(status().isUnauthorized());

        // The eviction invalidated the container session, so the new sign-in answers with a fresh one. The point
        // stands: the old browser's POST /login was served rather than refused by the session filter.
        MockHttpSession resumed = (MockHttpSession) mvc.perform(post("/api/v1/login")
                        .session(browser)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + secret + "\"}"))
                .andExpect(status().isOk())
                .andReturn()
                .getRequest()
                .getSession(false);

        mvc.perform(get("/api/v1/session").session(resumed))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(person.toString()));
    }

    @Test
    void aNonOwnerCannotListOrEndSessions() throws Exception {
        MockHttpSession observer = signInObserver();

        mvc.perform(get("/api/v1/sessions").session(observer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("READ_SESSIONS")));

        mvc.perform(delete("/api/v1/sessions/" + UUID.randomUUID())
                        .session(observer)
                        .with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("EVICT_SESSION")));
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
}
