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
package com.lightningpom.gateway.controlplane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.observation.ExpiredInstructionCounter;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.FileDirection;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The platform's own state as one HTTP read, answered by the gateway process that owns the route.
 *
 * <p>This suite used to live in the pipeline module, which was a leftover from the monolith: the route it
 * exercises ({@code /api/v1/ops/**}) belongs to the access gateway, and the roster and fleet pages it
 * aggregates are read from the shared kernel's stores. It therefore runs here against the assembled gateway,
 * and the data that used to arrive through identity's {@code /users} and {@code /tenants} doors is written
 * through the same store ports the console's own use cases write.
 *
 * <p>Every test works inside a tenant it created, so the counts are facts about behaviour rather than about
 * whichever test ran before it on a shared database file.
 */
@AutoConfigureMockMvc
@Import(GatewayBoundaryAuth.TestAuth.class)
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
    private AuditRecorder audit;

    @Autowired
    private ExpiredInstructionCounter expiredInstructions;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeAll
    static void startFromAnEmptyDatabase() throws IOException {
        Files.deleteIfExists(Path.of("target/ops-api-test.db"));
    }

    @Test
    void theSummaryAddsUpTheRosterAndTheFleetOfTheTenantYouStandIn() throws Exception {
        TenantId tenant = freshTenant();
        seedRoles(tenant);
        MockHttpSession admin = owner(tenant);
        createDisabledMember(tenant, "ops_watch", "a-chosen-secret-123");
        AgentId agent = enrollIn(tenant, "ops-edge");
        retire(tenant, agent);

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
        TenantId tenant = freshTenant();
        seedRoles(tenant);
        MockHttpSession admin = owner(tenant);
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
        seedRoles(TenantId.STANDALONE);
        MockHttpSession observer = GatewayBoundaryAuth.session(TenantId.STANDALONE, Role.OBSERVER);

        mvc.perform(get("/api/v1/ops/summary").session(observer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("READ_MEMBERSHIP")));
    }

    @Test
    void aThresholdOfZeroIsRefusedRatherThanMakingTheWholeFleetLookDead() throws Exception {
        seedRoles(TenantId.STANDALONE);
        MockHttpSession admin = owner(TenantId.STANDALONE);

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
        TenantId home = TenantId.STANDALONE;
        TenantId elsewhere = new TenantId(UUID.randomUUID());
        seedRoles(home);
        seedRoles(elsewhere);
        MockHttpSession admin = owner(home);
        createMember(home, "ops_home", "Ops Home", "a-home-secret-12345", Set.of(Role.OBSERVER), false);

        mvc.perform(get("/api/v1/ops/summary").session(admin))
                .andExpect(status().isOk())
                // operator plus the account just made, in the tenant the session stands in
                .andExpect(jsonPath("$.members").value(Matchers.greaterThanOrEqualTo(2)));

        MockHttpSession elsewhereAdmin = owner(elsewhere);
        mvc.perform(get("/api/v1/ops/summary").session(elsewhereAdmin))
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
     * exact distinction bought with a second stamp. The interesting assertion is not the token, it
     * is that the ceiling which was <em>not</em> passed produces no verdict about the other number: a page that
     * answered unasked questions would decide "what is abnormal" for the tenant through a parameter nobody sent.
     */
    @Test
    void thePageJudgesOnlyTheCeilingsTheCallerNames() throws Exception {
        TenantId tenant = freshTenant();
        seedRoles(tenant);
        MockHttpSession admin = owner(tenant);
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

        mvc.perform(get("/api/v1/ops/summary")
                        .session(GatewayBoundaryAuth.session(tenant, Role.OBSERVER))
                        .param("stalledMax", "0"))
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
        seedRoles(TenantId.STANDALONE);
        MockHttpSession admin = owner(TenantId.STANDALONE);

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
        seedRoles(TenantId.STANDALONE);
        MockHttpSession admin = owner(TenantId.STANDALONE);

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
        seedRoles(TenantId.STANDALONE);
        MockHttpSession admin = owner(TenantId.STANDALONE);

        mvc.perform(get("/api/v1/ops/summary").session(admin).param("stalledMax", "x".repeat(60)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("stalledMax must be a number, got " + "x".repeat(40) + "..."));
        mvc.perform(get("/api/v1/ops/summary").session(admin).param("stalledMax", "a\u0001b"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("stalledMax must be a number, got a b"));
    }

    /**
     * The 401 half of a decision recorded as "deliberately silent", later reversed on the
     * user's call: the contract in {@code docs/API.md} names one field, and an anonymous request is the FIRST
     * request an operator interface makes, so a body of nothing was the case a client would most reliably
     * render as an empty box.
     */
    @Test
    void anAnonymousCallIsAnsweredWithTheContractsOneField() throws Exception {
        mvc.perform(get("/api/v1/ops/summary"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string("{\"error\":\"not signed in\",\"code\":\"NOT_SIGNED_IN\"}"));
    }

    /**
     * The 404 half of that decision: an unknown {@code /api/} path is answered by this process's own handler
     * rather than by the container's default document, so a client sees the same two fields whether it reached
     * the packaged process or this harness.
     */
    @Test
    void anUnknownRouteKeepsTheErrorShapeInTheTestHarnessToo() throws Exception {
        seedRoles(TenantId.STANDALONE);
        mvc.perform(get("/api/v1/definitely-not-a-route").session(owner(TenantId.STANDALONE)))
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
        TenantId tenant = freshTenant();
        seedRoles(tenant);
        AgentId agent = enrollIn(tenant, "watch-edge");
        ledger.opened(TransferLedger.Transfer.beginning(
                "watch-stalled",
                tenant,
                agent,
                FileDirection.PUSH,
                "apps",
                "deploy/stalled.bin",
                1024,
                "sha",
                Instant.now().minus(Duration.ofHours(1))));
        MockHttpSession watcher = GatewayBoundaryAuth.session(tenant, Role.OBSERVER);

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
     * The third question in §6.3 was answered by the delivery's existing rule — reads do not enter the chain —
     * and a scrape is a read repeated. Asserting it here rather than leaving it to the rule matters because a
     * monitor is the one reader that comes back on a timer: if this route ever started appending, a tenant
     * would watch its own audit chain grow without anybody doing anything, which is the exact failure the rule
     * was written against.
     */
    @Test
    void pollingTheMonitorRouteBurnsNoChainSequence() throws Exception {
        TenantId tenant = TenantId.STANDALONE;
        seedRoles(tenant);
        MockHttpSession machine = GatewayBoundaryAuth.session(tenant, Role.OBSERVER);
        long before = headSeq(tenant);

        mvc.perform(get("/api/v1/ops/watch").session(machine)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/ops/watch").session(machine).param("stalledMax", "0"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/ops/summary").session(machine)).andExpect(status().isForbidden());

        assertThat(headSeq(tenant))
                .as("three reads on the monitor surface, one of them refused, and the chain head has not moved")
                .isEqualTo(before);
    }

    /**
     * The count of filed instructions that aged out, read off the wire rather than off the record behind it.
     * The number is not a fixture: two instructions are filed through the store's own port with a request
     * instant outside the one-day window, and the prune that drops them is the one a real command rides, so
     * the reading travels store → counter → use case → JSON. Only the age is injected, because the
     * alternative is waiting a day.
     */
    @Test
    void theOperatorsPageSaysHowManyFiledInstructionsTheLastPruneDropped() throws Exception {
        TenantId tenant = freshTenant();
        seedRoles(tenant);
        MockHttpSession admin = owner(tenant);
        AgentId agent = enrollIn(tenant, "prune-summary-edge");
        fileInstructionsOlderThanTheWindow(tenant, agent, 2);
        rideThePrune();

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
        TenantId tenant = freshTenant();
        seedRoles(tenant);
        MockHttpSession admin = owner(tenant);
        AgentId agent = enrollIn(tenant, "prune-watch-edge");
        fileInstructionsOlderThanTheWindow(tenant, agent, 3);
        rideThePrune();

        mvc.perform(get("/api/v1/ops/watch").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expiredAbortInstructions").value(3))
                .andExpect(jsonPath("$.members").doesNotExist());
    }

    /**
     * The prune rides on the next command that travels the socket; this process has no agent session, so the
     * two calls the gateway's command gateway makes are reproduced here in order.
     */
    private void rideThePrune() {
        int dropped = aborts.collect(Instant.now(), CommandAbortStore.INSTRUCTION_KEEP);
        expiredInstructions.record(dropped);
    }

    private void fileInstructionsOlderThanTheWindow(TenantId tenant, AgentId agent, int count) {
        Instant aged = Instant.now().minus(CommandAbortStore.INSTRUCTION_KEEP).minus(Duration.ofHours(1));
        for (int i = 0; i < count; i++) {
            assertThat(aborts.request(tenant, agent, "aged-" + UUID.randomUUID(), "filed before the window", aged))
                    .as("an instruction this tenant files for its own machine is accepted")
                    .isTrue();
        }
    }

    private long headSeq(TenantId tenant) {
        List<AuditChainEntry> newest = audit.chainBefore(tenant, Long.MAX_VALUE, 1);
        return newest.isEmpty() ? 0 : newest.getFirst().seq();
    }

    private static TenantId freshTenant() {
        return new TenantId(UUID.randomUUID());
    }

    private MockHttpSession owner(TenantId tenant) {
        return GatewayBoundaryAuth.session(tenant, Role.OWNER);
    }

    private void createMember(
            TenantId tenant,
            String loginName,
            String displayName,
            String secret,
            Set<Role> roles,
            boolean awaitingRotation) {
        // No sign-in happens here, so the stored secret's shape is irrelevant; a stable placeholder keeps
        // the row a local account without pulling identity's hasher into this process.
        UserAccount account = awaitingRotation
                ? UserAccount.localAwaitingRotation(
                        UUID.randomUUID(), loginName, displayName, "noop-hash:" + secret, Instant.now())
                : UserAccount.local(UUID.randomUUID(), loginName, displayName, "noop-hash:" + secret, Instant.now());
        users.save(account, tenant, roles, Instant.now());
    }

    /** A member whose account is already suspended: the page counts it as present but unable to sign in. */
    private void createDisabledMember(TenantId tenant, String loginName, String secret) {
        users.save(
                new UserAccount(
                        UUID.randomUUID(),
                        loginName,
                        "Suspended",
                        "noop-hash:" + secret,
                        UserAccount.Origin.LOCAL,
                        UserAccount.Status.DISABLED,
                        true,
                        Instant.now()),
                tenant,
                Set.of(Role.OBSERVER),
                Instant.now());
    }

    private AgentId enrollIn(TenantId tenant, String name) {
        AgentId id = AgentId.random();
        Instant now = Instant.now();
        agents.save(new AgentRecord(id, tenant, name, "key-" + name, "1.0.0", now, now, null));
        assertThat(agents.list(tenant)).extracting(AgentRecord::name).contains(name);
        return id;
    }

    private void retire(TenantId tenant, AgentId id) {
        agents.markRevoked(tenant, id, Instant.now());
    }

    /**
     * Copies of the built-in roles, the same rows identity's {@code RbacBootstrapRunner} writes for a tenant it
     * creates. This process boots alone, so a tenant the test invents has no rows yet and the permission binding
     * filter would resolve nothing.
     */
    private void seedRoles(TenantId tenant) {
        Instant now = Instant.now();
        for (Role role : Role.values()) {
            String slug = role.name().toLowerCase(Locale.ROOT);
            String roleId = jdbc
                    .query(
                            "SELECT id FROM tenant_role WHERE tenant_id = ? AND slug = ?",
                            (rs, _) -> rs.getString(1),
                            tenant.value().toString(),
                            slug)
                    .stream()
                    .findFirst()
                    .orElseGet(() -> {
                        String id = UUID.randomUUID().toString();
                        jdbc.update(
                                "INSERT INTO tenant_role (id, tenant_id, template_id, slug, name_key, builtin,"
                                        + " version, created_at_epoch_millis, created_by)"
                                        + " VALUES (?, ?, NULL, ?, ?, 1, 0, ?, ?)",
                                id,
                                tenant.value().toString(),
                                slug,
                                "role." + slug,
                                now.toEpochMilli(),
                                "system");
                        return id;
                    });
            for (Action action : RoleBasedAuthorizer.grantsOf(role)) {
                jdbc.update(
                        "INSERT INTO tenant_role_action (tenant_id, role_id, action)"
                                + " SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM tenant_role_action"
                                + " WHERE tenant_id = ? AND role_id = ? AND action = ?)",
                        tenant.value().toString(),
                        roleId,
                        action.name(),
                        tenant.value().toString(),
                        roleId,
                        action.name());
            }
            for (ResourceType type : ResourceType.values()) {
                jdbc.update(
                        "INSERT INTO tenant_role_scope (tenant_id, role_id, resource_type, kind)"
                                + " SELECT ?, ?, ?, 'TENANT' WHERE NOT EXISTS (SELECT 1 FROM tenant_role_scope"
                                + " WHERE tenant_id = ? AND role_id = ? AND resource_type = ?)",
                        tenant.value().toString(),
                        roleId,
                        type.name(),
                        tenant.value().toString(),
                        roleId,
                        type.name());
            }
        }
        // This process boots without identity's bootstrap runner, so the founder of an invented tenant is
        // written here. It is a full role, which also satisfies the store's last-full-role guard for the
        // first member the test adds. Roles are seeded first: the store mirrors a member's legacy role only
        // when the tenant's role row already exists. The login is unique per call so seeding the same tenant
        // twice (or two tenants in one test) never collides on the global user table.
        UserAccount owner = UserAccount.local(
                UUID.randomUUID(),
                "ops_admin_" + UUID.randomUUID().toString().substring(0, 8),
                "Ops Admin",
                "noop-hash:founder",
                Instant.now());
        users.save(owner, tenant, Set.of(Role.OWNER), now);
    }
}
