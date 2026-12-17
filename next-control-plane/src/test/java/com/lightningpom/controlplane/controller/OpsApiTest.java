package com.lightningpom.controlplane.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.FileDirection;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * The platform's own state as one HTTP read, over the real SQLite adapter.
 *
 * <p>Every test here works inside a tenant it created, for a reason the handoff doc has already been bitten by
 * once: this class shares one database file with its own earlier tests, so the roster and fleet of
 * {@code TenantId.STANDALONE} grow with whichever test ran before. Absolute numbers about that tenant would
 * pass or fail on test order rather than on behaviour, which is the worst possible property for a page whose
 * whole job is to be trustworthy.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret"
        })
class OpsApiTest {

    /** Random per run: the file outlives the context, so a fixed name would carry the previous run's rows into this one. */
    private static final String DATABASE = "target/ops-api-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static final String ADMIN = "sre_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final String VIEWER = "ops_viewer";
    private static final String VIEWER_SECRET = "a-viewer-secret-long-enough";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private UserStore users;

    @Autowired
    private AgentStore agents;

    @Autowired
    private TransferLedger ledger;

    @Autowired
    private CommandAbortStore aborts;

    @Autowired
    private PasswordHasher hasher;

    @BeforeAll
    static void startFromAnEmptyDatabase() throws IOException {
        Files.deleteIfExists(Path.of("target/ops-api-test.db"));
    }

    @Test
    void theSummaryAddsUpTheRosterAndTheFleetOfTheTenantYouStandIn() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String tenantId = createTenant(admin, "ops plant");
        enter(admin, tenantId);

        MvcResult created = mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"ops_watch\",\"password\":\"a-chosen-secret-123\","
                                + "\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated())
                .andReturn();
        Object watch = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
        String watchId = String.valueOf(watch);

        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + watchId + "\"}"))
                .andExpect(status().isNoContent());

        AgentId agent = enrollIn(new TenantId(UUID.fromString(tenantId)), "ops-edge");
        mvc.perform(MockMvcRequestBuilders.delete("/api/v1/agents/" + agent)
                        .session(admin)
                        .with(csrf()))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/ops/summary").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members").value(2))
                // the bootstrap operator is the only owner here, and the suspended observer is not one
                .andExpect(jsonPath("$.activeOwners").value(1))
                .andExpect(jsonPath("$.cannotSignIn").value(1))
                // the account created with a typed-in secret still owes the change, and the page says so
                .andExpect(jsonPath("$.owingPasswordChange").value(1))
                .andExpect(jsonPath("$.agents").value(1))
                .andExpect(jsonPath("$.revokedAgents").value(1))
                // the only machine was retired before it ever spoke; retirement explains its silence, so
                // neither of the two live buckets names it and the page does not ask anyone to look
                .andExpect(jsonPath("$.staleAgents").value(0))
                .andExpect(jsonPath("$.neverSeenAgents").value(0))
                .andExpect(jsonPath("$.heartbeatStaleAgents").value(0))
                .andExpect(jsonPath("$.inFlightTransfers").value(0))
                // no command ran with a rolled-back audit row on this instance
                .andExpect(jsonPath("$.auditGaps").value(0))
                .andExpect(jsonPath("$.complete").value(true));
    }

    /**
     * The three machine states the front page subtracts: a machine that never heartbeated since enrollment, one
     * that did and has now gone quiet, and one that was retired. The retired row still counts as stale, because
     * that field keeps its older meaning; the two new buckets exclude it so the subtraction cannot call a
     * retired machine active or ask an operator to look at one that is gone on purpose.
     */
    @Test
    void thePageSeparatesNeverSeenFromHeartbeatStaleAndRetired() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String tenantId = createTenant(admin, "ops heartbeats");
        enter(admin, tenantId);
        TenantId tenant = new TenantId(UUID.fromString(tenantId));
        Instant now = Instant.now();

        AgentId fresh = AgentId.random();
        agents.save(new AgentRecord(
                fresh,
                tenant,
                "never-spoke",
                "key-never",
                "1.0.0",
                now.minus(Duration.ofHours(2)),
                now.minus(Duration.ofHours(2)),
                null));
        AgentId quiet = AgentId.random();
        agents.save(new AgentRecord(
                quiet,
                tenant,
                "quiet",
                "key-quiet",
                "1.0.0",
                now.minus(Duration.ofHours(2)),
                now.minus(Duration.ofMinutes(30)),
                null));
        AgentId active = AgentId.random();
        agents.save(new AgentRecord(
                active,
                tenant,
                "active",
                "key-active",
                "1.0.0",
                now.minus(Duration.ofHours(2)),
                now.minusSeconds(30),
                null));
        AgentId retired = AgentId.random();
        agents.save(new AgentRecord(
                retired,
                tenant,
                "retired",
                "key-retired",
                "1.0.0",
                now.minus(Duration.ofHours(3)),
                now.minus(Duration.ofHours(2)),
                now.minus(Duration.ofHours(1))));

        mvc.perform(get("/api/v1/ops/summary").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.agents").value(4))
                .andExpect(jsonPath("$.revokedAgents").value(1))
                // stale keeps its older meaning: every old last-seen, revoked and never-seen included
                .andExpect(jsonPath("$.staleAgents").value(3))
                .andExpect(jsonPath("$.neverSeenAgents").value(1))
                .andExpect(jsonPath("$.heartbeatStaleAgents").value(1));
    }

    /**
     * The rule that decided there would be no new permission for this route: a composite read is granted by the
     * strictest fact it carries, and that fact is the roster. If the summary were open to an observer because
     * each transfer number on it is, the page would be a way to read {@code GET /api/v1/tenants/members}
     * contents without being allowed to read them.
     */
    @Test
    void anObserverCannotReadThePageThatSummarisesItsOwnRoster() throws Exception {
        MockHttpSession observer = signInViewer();

        mvc.perform(get("/api/v1/ops/summary").session(observer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("READ_MEMBERSHIP")));

        // and the fleet list the observer is allowed to read stays allowed
        mvc.perform(get("/api/v1/agents").session(observer)).andExpect(status().isOk());
    }

    @Test
    void aThresholdOfZeroIsRefusedRatherThanMakingTheWholeFleetLookDead() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(get("/api/v1/ops/summary").session(admin).param("staleMinutes", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("staleAfter")));
    }

    /**
     * The numbers belong to the tenant the session stands in, not to the box. Without this, a page that looks
     * like a health report would be an accidental cross-tenant aggregate — the exact shape the port's javadoc
     * has refused at every other read.
     */
    @Test
    void enteringAnotherTenantChangesEveryNumberOnThePage() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"ops_home\",\"password\":\"a-home-secret-12345\","
                                + "\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated());
        String tenantId = createTenant(admin, "ops elsewhere");

        mvc.perform(get("/api/v1/ops/summary").session(admin))
                .andExpect(status().isOk())
                // operator plus the account just made, in the tenant the session stands in
                .andExpect(jsonPath("$.members").value(Matchers.greaterThanOrEqualTo(2)));

        enter(admin, tenantId);

        mvc.perform(get("/api/v1/ops/summary").session(admin))
                .andExpect(status().isOk())
                // the founder alone, which is who is in this tenant
                .andExpect(jsonPath("$.members").value(1))
                .andExpect(jsonPath("$.activeOwners").value(1))
                .andExpect(jsonPath("$.agents").value(0))
                .andExpect(jsonPath("$.cannotSignIn").value(0));
    }

    /**
     * The verdict parameters, over the same route: what a caller that never asks gets, what a caller that asks
     * gets, and that asking does not widen who may read.
     *
     * <p>One row carries both facts here — in flight, stale by an hour, and cancelled — because the two shapes
     * the page reports must not collapse: filing a cancel touches the row without moving its bytes, which is the
     * exact distinction {@code T10d} bought with a second stamp. The interesting assertion is not the token, it
     * is that the ceiling which was <em>not</em> passed produces no verdict about the other number: a page that
     * answered unasked questions would decide "what is abnormal" for the tenant through a parameter nobody sent.
     */
    @Test
    void thePageJudgesOnlyTheCeilingsTheCallerNames() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String tenantId = createTenant(admin, "ops verdicts");
        enter(admin, tenantId);
        TenantId tenant = new TenantId(UUID.fromString(tenantId));
        AgentId agent = enrollIn(tenant, "verdict-edge");

        Instant anHourAgo = Instant.now().minus(Duration.ofHours(1));
        ledger.opened(TransferLedger.Transfer.beginning(
                "ops-stalled",
                tenant,
                agent,
                FileDirection.PUSH,
                "apps",
                "deploy/stalled.bin",
                1024,
                "sha",
                anHourAgo));
        ledger.requestCancel(tenant, "ops-stalled", "an operator pressed it", Instant.now());

        mvc.perform(get("/api/v1/ops/summary").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stalledInFlightTransfers").value(1))
                .andExpect(jsonPath("$.cancelRequestedTransfers").value(1))
                .andExpect(jsonPath("$.judged").value(false))
                .andExpect(jsonPath("$.flags").value(Matchers.hasSize(0)));

        mvc.perform(get("/api/v1/ops/summary").session(admin).param("stalledMax", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.judged").value(true))
                .andExpect(jsonPath("$.flags").value(Matchers.contains("stalledInFlightTransfers=1>0")));

        mvc.perform(get("/api/v1/ops/summary").session(admin).param("cancelRequestedMax", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.judged").value(true))
                .andExpect(jsonPath("$.flags").value(Matchers.contains("cancelRequestedTransfers=1>0")));

        mvc.perform(get("/api/v1/ops/summary").session(signInViewer()).param("stalledMax", "0"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("READ_MEMBERSHIP")));
    }

    /**
     * A negative ceiling is refused rather than guessed at: read as "never red" it would hide the row the caller
     * was worried about, and read as "always red" it would alarm for nothing. Same 400 the silence threshold
     * already gets, and for the same reason.
     */
    @Test
    void aNegativeCeilingIsRefusedAsABadRequest() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(get("/api/v1/ops/summary").session(admin).param("stalledMax", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("stalledMax must be zero or more, got -1"));
        mvc.perform(get("/api/v1/ops/summary").session(admin).param("cancelRequestedMax", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("cancelRequestedMax must be zero or more, got -1"));
    }

    /**
     * A ceiling that is not a number is the same class of caller mistake as a negative one. Measured before
     * this test existed, the answer was the JDK's own {@code For input string: "many"} — a 400 that named the
     * value and not the parameter, which on a route with three numeric parameters tells an operator nothing.
     * {@code staleMinutes} is asked here too because it is older than the ceilings and had the same hole.
     */
    @Test
    void aCeilingThatIsNotANumberIsRefusedNamingWhichParameterItWas() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(get("/api/v1/ops/summary").session(admin).param("stalledMax", "many"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("stalledMax must be a number, got many"));
        mvc.perform(get("/api/v1/ops/summary").session(admin).param("cancelRequestedMax", "many"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("cancelRequestedMax must be a number, got many"));
        mvc.perform(get("/api/v1/ops/summary").session(admin).param("staleMinutes", "many"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("staleMinutes must be a number, got many"));
    }

    /**
     * The offending text is echoed because it is the thing the operator needs to see — so it is cut and
     * scrubbed first. Everything in a query string came from the caller, and this body is rendered by whatever
     * tool asked the question.
     */
    @Test
    void theOffendingValueIsEchoedBoundedAndWithoutControlCharacters() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(get("/api/v1/ops/summary").session(admin).param("stalledMax", "x".repeat(60)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("stalledMax must be a number, got " + "x".repeat(40) + "..."));
        mvc.perform(get("/api/v1/ops/summary").session(admin).param("stalledMax", "a\u0001b"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("stalledMax must be a number, got a b"));
    }

    /**
     * The three shapes a request can have wrong before it reaches any of this delivery's own code, measured
     * first: a wrong verb and a wrong content type both answered with a bare status and no body, while a bad id
     * answered with the JDK's own words naming nothing but "a string". Each of the three now says what to do
     * differently, because that is the only reason a body exists.
     */
    @Test
    void aWrongMethodIsRefusedSayingWhichMethodTheRouteTakes() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(get("/api/v1/users/disable").session(admin))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.error").value("GET is not the method this route takes; it takes POST"));
    }

    @Test
    void aWrongContentTypeIsRefusedSayingWhatTheRouteReads() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        var answered = mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("somebody"))
                .andExpect(status().isUnsupportedMediaType())
                .andReturn()
                .getResponse()
                .getContentAsString();

        // pinned whole, not as a prefix: the JSON routes of this delivery read exactly one type, so there is
        // nothing framework-dependent in this sentence to leave out (asserting on the field would hide the
        // envelope, and the envelope is the thing a monitor parses)
        assertThat(answered)
                .isEqualTo(
                        "{\"error\":\"text/plain is not a content type this route reads; it reads application/json\",\"code\":\"WRONG_CONTENT_TYPE\"}");
    }

    @Test
    void anIdThatIsNotAUuidIsRefusedSayingWhatWasExpected() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(get("/api/v1/agents/not-a-uuid/transfers").session(admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("an agent id has to be a UUID"));
    }

    /**
     * The 401 half of a decision {@code T78} recorded as "deliberately silent", reversed in {@code T111} on the
     * user's call: the contract in {@code docs/API.md} names one field, and an anonymous request is the FIRST
     * request an operator interface makes, so a body of nothing was the case a client would most reliably
     * render as an empty box. Two names, not one, because the old method pinned two decisions and a red there
     * could not say which one moved - the same reasoning that split {@code T106}'s bootstrap claims.
     */
    @Test
    void anAnonymousCallIsAnsweredWithTheContractsOneField() throws Exception {
        mvc.perform(get("/api/v1/ops/summary"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string("{\"error\":\"not signed in\",\"code\":\"NOT_SIGNED_IN\"}"));
    }

    /**
     * The 404 half of that decision, closed by {@code T154} on the user's call (2026-11-09). Until then the two
     * halves disagreed, and the disagreement was the point: <b>inside MockMvc</b> an unknown {@code /api/} path
     * was answered with a status and an empty body, while <b>the packaged control plane</b> answered Boot's
     * default document - {@code {"timestamp","status","error","path"}} - measured on the unpacked archive
     * (HANDOFF §10, the {@code T111} run), because a real container forwards an unmatched path to {@code /error}
     * and MockMvc does not. A claim about "the body is empty" was really a claim about the harness.
     *
     * <p>{@code T154} made {@code ApiExceptionHandler} answer the two not-found exceptions, so the shipped
     * process and this harness now carry the same two fields. The assertion below is about that shape, in
     * both places, rather than about an empty body in one of them.
     */
    @Test
    void anUnknownRouteKeepsTheErrorShapeInTheTestHarnessToo() throws Exception {
        mvc.perform(get("/api/v1/definitely-not-a-route").session(signIn(ADMIN, ADMIN_SECRET)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("UNKNOWN_PATH"));
    }

    /**
     * The monitor's own page. What matters here is what is <em>not</em> in the answer: a session that has never
     * been allowed to read the roster can still ask whether bytes stopped moving, and the roster keys are not
     * merely unpopulated on this route — they do not exist on it. The same session against the operator's page
     * is still refused by the roster's own action, which is the pairing that keeps the two from collapsing
     * into one page later.
     */
    @Test
    void aMonitorReadsTheFleetWithoutEverSeeingWhoAdministersTheTenant() throws Exception {
        AgentId agent = enrollIn(TenantId.STANDALONE, "watch-edge");
        ledger.opened(TransferLedger.Transfer.beginning(
                "watch-stalled",
                TenantId.STANDALONE,
                agent,
                FileDirection.PUSH,
                "apps",
                "deploy/stalled.bin",
                1024,
                "sha",
                Instant.now().minus(Duration.ofHours(1))));
        MockHttpSession watcher = signInViewer();

        mvc.perform(get("/api/v1/ops/watch").session(watcher).param("stalledMax", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stalledInFlightTransfers").value(1))
                .andExpect(jsonPath("$.inFlightTransfers").value(1))
                .andExpect(jsonPath("$.judged").value(true))
                .andExpect(jsonPath("$.flags").value(Matchers.contains("stalledInFlightTransfers=1>0")))
                .andExpect(jsonPath("$.members").doesNotExist())
                .andExpect(jsonPath("$.activeOwners").doesNotExist())
                .andExpect(jsonPath("$.cannotSignIn").doesNotExist())
                .andExpect(jsonPath("$.owingPasswordChange").doesNotExist());

        mvc.perform(get("/api/v1/ops/summary").session(watcher))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("READ_MEMBERSHIP")));
    }

    /**
     * The decided shape, run end to end rather than assumed. §6.3 picked "a real machine account", and the
     * account that reaches this route is created by an operator through the shipped surface — which means it
     * arrives owing a password change ({@code T8g}), the one rule that decides whether a monitor can poll at
     * all. The order below is the order an operator would do it in, and each step is a fact nobody had strung
     * together: the credential logs in, is refused the fleet until it is replaced, and after that the monitor
     * route opens while the roster route stays shut.
     */
    @Test
    void aMachineAccountCreatedThroughTheShippedSurfaceReachesTheMonitorRouteAndNothingMore() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String login = "monitor-" + UUID.randomUUID().toString().substring(0, 8);
        String issued = "an-admin-chosen-secret";

        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + issued + "\","
                                + "\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated());

        MockHttpSession machine = signIn(login, issued);

        mvc.perform(get("/api/v1/ops/watch").session(machine))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("/api/v1/session/password")));

        String own = "the-monitor-chose-this-one";
        mvc.perform(post("/api/v1/session/password")
                        .session(machine)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + issued + "\",\"newPassword\":\"" + own + "\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/ops/watch").session(machine))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.judged").value(false))
                .andExpect(jsonPath("$.members").doesNotExist());

        mvc.perform(get("/api/v1/ops/summary").session(machine))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("READ_MEMBERSHIP")));

        // the account is usable by the credential its own holder chose, not the one an operator issued
        mvc.perform(get("/api/v1/ops/watch").session(signIn(login, own))).andExpect(status().isOk());
    }

    /**
     * The third question in §6.3 was answered by the delivery's existing rule — reads do not enter the chain —
     * and a scrape is a read repeated. Asserting it here rather than leaving it to the rule matters because a
     * monitor is the one reader that comes back on a timer: if this route ever started appending, a tenant
     * would watch its own audit chain grow without anybody doing anything, which is the exact failure the rule
     * was written against.
     */
    @Test
    void pollingTheMonitorRouteBurnsNoChainSequence() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        MockHttpSession machine = signInViewer();
        long before = headSeq(admin);

        mvc.perform(get("/api/v1/ops/watch").session(machine)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/ops/watch").session(machine).param("stalledMax", "0"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/ops/summary").session(machine)).andExpect(status().isForbidden());

        Assertions.assertThat(headSeq(admin))
                .as("three reads on the monitor surface, one of them refused, and the chain head has not moved")
                .isEqualTo(before);
    }

    /**
     * The count of filed instructions that aged out, read off the wire rather than off the record behind it.
     * The number is not a fixture: two instructions are filed through the store's own port with a request
     * instant outside the one-day window, and the prune that drops them is the one a real abort rides on, so
     * the reading travels store → gateway → counter → use case → JSON. Only the age is injected, because the
     * alternative is waiting a day.
     *
     * <p>Two rather than one, so a boundary that hard-codes a plausible number is caught as well as one that
     * sends nothing: the count has to be the count that prune actually dropped.
     */
    @Test
    void theOperatorsPageSaysHowManyFiledInstructionsTheLastPruneDropped() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String tenantId = createTenant(admin, "ops prune summary");
        enter(admin, tenantId);
        TenantId tenant = new TenantId(UUID.fromString(tenantId));
        AgentId agent = enrollIn(tenant, "prune-summary-edge");
        fileInstructionsOlderThanTheWindow(tenant, agent, 2);

        mvc.perform(post("/api/v1/agents/" + agent + "/commands/" + UUID.randomUUID() + "/abort")
                        .session(admin)
                        .with(csrf())
                        .param("reason", "the ride the prune comes in on"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.outcome").value("recorded"));

        mvc.perform(get("/api/v1/ops/summary").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expiredAbortInstructions").value(2));
    }

    /**
     * The same reading on the route a monitoring process polls. It gets its own prune and its own count, so a
     * boundary that wired only the operator's page is caught here and nowhere else.
     */
    @Test
    void theMonitorPageCarriesTheSamePruneCountAsTheOperatorsPage() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String tenantId = createTenant(admin, "ops prune watch");
        enter(admin, tenantId);
        TenantId tenant = new TenantId(UUID.fromString(tenantId));
        AgentId agent = enrollIn(tenant, "prune-watch-edge");
        fileInstructionsOlderThanTheWindow(tenant, agent, 3);

        mvc.perform(post("/api/v1/agents/" + agent + "/commands/" + UUID.randomUUID() + "/abort")
                        .session(admin)
                        .with(csrf())
                        .param("reason", "the ride the prune comes in on"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.outcome").value("recorded"));

        mvc.perform(get("/api/v1/ops/watch").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expiredAbortInstructions").value(3))
                .andExpect(jsonPath("$.members").doesNotExist());
    }

    private void fileInstructionsOlderThanTheWindow(TenantId tenant, AgentId agent, int count) {
        Instant aged = Instant.now().minus(CommandAbortStore.INSTRUCTION_KEEP).minus(Duration.ofHours(1));
        for (int i = 0; i < count; i++) {
            assertThat(aborts.request(tenant, agent, "aged-" + UUID.randomUUID(), "filed before the window", aged))
                    .as("an instruction this tenant files for its own machine is accepted")
                    .isTrue();
        }
    }

    private long headSeq(MockHttpSession admin) throws Exception {
        var result = mvc.perform(get("/api/v1/audit/tail").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intact").value(true))
                .andReturn();
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.entries[0].seq")).longValue();
    }

    private String createTenant(MockHttpSession admin, String displayName) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/tenants")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"" + displayName + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        Object tenant = JsonPath.read(result.getResponse().getContentAsString(), "$.tenant");
        return String.valueOf(tenant);
    }

    private void enter(MockHttpSession session, String tenantId) throws Exception {
        mvc.perform(post("/api/v1/tenants/select")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenantId + "\"}"))
                .andExpect(status().isOk());
    }

    private AgentId enrollIn(TenantId tenant, String name) {
        AgentId id = AgentId.random();
        Instant now = Instant.now();
        agents.save(new AgentRecord(id, tenant, name, "key-" + name, "1.0.0", now, now, null));
        assertThat(agents.list(tenant)).extracting(AgentRecord::name).contains(name);
        return id;
    }

    private MockHttpSession signInViewer() throws Exception {
        if (users.findByLogin(VIEWER).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(),
                            VIEWER,
                            "Ops Viewer",
                            hasher.hash(VIEWER_SECRET.toCharArray()),
                            Instant.now()),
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
}
