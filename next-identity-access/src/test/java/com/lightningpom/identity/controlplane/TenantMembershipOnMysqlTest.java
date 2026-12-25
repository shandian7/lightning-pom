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
package com.lightningpom.identity.controlplane;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.identity.core.usecase.RevokeMembershipUseCase;
import com.lightningpom.identity.core.usecase.SetAccountStatusUseCase;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The tenant surface — found, entered, one person added, one role taken back — over the engine the cluster
 * delivery actually ships on.
 *
 * <p>{@code TenantApiTest} is the same set of HTTP calls against SQLite, and it has been green for a long
 * time. That proves the controllers and the use cases agree; it does not prove that the two newest statements
 * in {@code JdbcUserStore} — the role-keyed delete and the {@code COUNT(DISTINCT user_id)} the last-owner
 * refusal rests on — do the same thing on InnoDB, where the row that was deleted and the rows counted sit
 * under a real concurrency regime rather than under a test's assumptions. {@code ClusterAssemblyTest} only
 * ever founded and entered; nothing on MySQL has revoked.
 *
 * <p>The second test closes the concurrent-owner revocation case. Run
 * against the first version of the guard — count, then delete, then append — this loop stranded <b>8 of 8</b>
 * tenants with no owner, because both revokers read the count as two before either write landed. Taking the
 * count <em>after</em> the tenant's chain-head upsert makes it <b>0 of 8</b>: the second writer blocks on that
 * row, and when it resumes there is one owner left and the refusal fires. So the assertion below is a pinned
 * guarantee rather than a measurement, and the chain still has to read as one contiguous, forward-linked
 * sequence whichever way the two transactions are ordered.
 */
@ActiveProfiles("cluster")
@AutoConfigureMockMvc
@Tag("cluster-delivery")
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
@SpringBootTest
class TenantMembershipOnMysqlTest {

    private static final String BOOTSTRAP_LOGIN = "cluster_admin";
    private static final String BOOTSTRAP_PASSWORD = "cluster-operator-secret";

    /** Names and public keys are unique constraints on a real engine, so every run needs its own. */
    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("lightningpom.security.bootstrap-admin-login", () -> BOOTSTRAP_LOGIN);
        registry.add("lightningpom.security.bootstrap-admin-password", () -> BOOTSTRAP_PASSWORD);
        // This suite drives the operator API through MockMvc's MockHttpSession, which is the container's session
        // and not the Spring Session store's: with the shared store active the session would have to travel as a
        // real cookie instead. The distributed session is proved end-to-end on this same assembly and engine by
        // ClusterSessionStoreTest, so these tenant-membership claims stay on the container session rather than
        // turning a MockMvc session refactor into part of a membership test.
        registry.add("lightningpom.audit.anchoring", () -> "explicitly-disabled");
        registry.add("lightningpom.internal.token", () -> "cluster-test-token");
        registry.add("spring.datasource.url", () -> System.getProperty("lightningpom.test.mysql.url"));
        registry.add(
                "spring.datasource.username", () -> System.getProperty("lightningpom.test.mysql.username", "root"));
        registry.add("spring.datasource.password", () -> System.getProperty("lightningpom.test.mysql.password", ""));
        registry.add("spring.autoconfigure.exclude", () ->
                new String[] {"org.springframework.boot.session.jdbc.autoconfigure.JdbcSessionAutoConfiguration"});
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @Autowired
    private AuditRecorder audit;

    @Autowired
    private RevokeMembershipUseCase revokeMembership;

    @Autowired
    private SetAccountStatusUseCase setAccountStatus;

    @Test
    void aRoleTakenBackOnMysqlStaysTakenBack() throws Exception {
        MockHttpSession admin = signIn(BOOTSTRAP_LOGIN, BOOTSTRAP_PASSWORD);
        String tenantId = createTenant(admin, "mysql plant " + RUN);

        UUID person = UUID.randomUUID();
        users.save(
                UserAccount.local(
                        person,
                        "mysql_member_" + RUN,
                        "Mysql Member",
                        hasher.hash(("member-" + RUN).toCharArray()),
                        Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OBSERVER),
                Instant.now());

        enter(admin, tenantId);
        mvc.perform(post("/api/v1/tenants/members")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + person + "\",\"roles\":[\"OPERATOR\",\"OBSERVER\"]}"))
                .andExpect(status().isNoContent());
        assertEquals(
                2,
                users.rolesOf(person, new TenantId(UUID.fromString(tenantId))).size(),
                "the grant went into InnoDB, not only into the response");

        mvc.perform(post("/api/v1/tenants/members/revoke")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + person + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isNoContent());

        assertEquals(
                Set.of(Role.OBSERVER),
                users.rolesOf(person, new TenantId(UUID.fromString(tenantId))),
                "the role-keyed delete removed exactly the one row it named");

        MockHttpSession member = signIn("mysql_member_" + RUN, "member-" + RUN);
        mvc.perform(post("/api/v1/tenants/select")
                        .session(member)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenantId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles[0]").value("OBSERVER"));

        // And the refusal that protects the tenant is the engine's own answer, not a cached one: the founder
        // alone in a fresh tenant cannot remove their own ownership.
        String solo = createTenant(admin, "mysql solo " + RUN);
        enter(admin, solo);
        String self = JsonPath.read(
                mvc.perform(get("/api/v1/session").session(admin))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.id");
        mvc.perform(post("/api/v1/tenants/members/revoke")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + self + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(Matchers.containsString("last owner")));

        List<AuditChainEntry> chain = audit.chainAfter(new TenantId(UUID.fromString(tenantId)), 0, 50);
        assertTrue(
                chain.stream()
                        .anyMatch(entry -> RevokeMembershipUseCase.ACTION.equals(
                                entry.event().action())),
                "the revoke is readable on the tenant's own chain: " + actions(chain));
        assertTrue(sequenced(chain), "and the events arrived in sequence, not as a hole");
    }

    /**
     * The backwards read on the engine the cluster delivery actually runs on.
     *
     * <p>The SQLite store test already pins the SQL shape; what this adds is InnoDB's answer, and the thing that
     * can only go wrong here is order: {@code ORDER BY seq DESC LIMIT n} walks a primary key that was built
     * ascending backwards, and a database that returned the right rows in the wrong order would still let the
     * use case verify its page — the anchor link is checked against the row below, and rows below are exactly
     * what a mis-ordered page puts in the wrong place. So the assertion is against the forward read of the same
     * chain, on the same connection pool, in the same run.
     */
    @Test
    void theTailPageComesBackNewestFirstOutOfInnoDB() throws Exception {
        MockHttpSession admin = signIn(BOOTSTRAP_LOGIN, BOOTSTRAP_PASSWORD);
        String tenantId = createTenant(admin, "mysql tail " + RUN);
        TenantId tenant = new TenantId(UUID.fromString(tenantId));
        // Twice on purpose: create + select + select is three events, and a page of two can only report an
        // older row if there is a third one to be older than it.
        enter(admin, tenantId);
        enter(admin, tenantId);

        List<AuditChainEntry> forward = audit.chainAfter(tenant, 0, 100);
        assertTrue(forward.size() >= 3, "this fixture needs three events to have a row below its own tail");

        List<AuditChainEntry> tail = audit.chainBefore(tenant, Long.MAX_VALUE, 2);
        assertEquals(forward.getLast().seq(), tail.getFirst().seq(), "InnoDB hands back the newest row first");
        assertEquals(forward.get(forward.size() - 2).seq(), tail.get(1).seq(), "and the one under it, in that order");
        assertEquals(
                forward.get(forward.size() - 3).hash(),
                tail.get(1).prevHash(),
                "the link points at the row before it, whichever direction the read came from — and that row "
                        + "is one place further down than the second row of the page, which is the whole reason "
                        + "a tail page has to look one row past its own end");

        // The HTTP tail page lives in next-audit-service's AuditController, which this module does not depend
        // on; a MockMvc call to /api/v1/audit/tail here would 404 by construction. The adapter-level
        // chainBefore assertions above are the InnoDB ordering claim this suite owns.
    }

    /**
     * The concurrent-owner revocation case, measured and then closed: two owners of one
     * tenant both revoke their own ownership at the same instant, each inside its own transaction.
     *
     * <p>It still refuses exactly one of them, which was first measured here — but no longer for
     * the reason written in this note at the time. The count-then-delete ordering it credited was, on later
     * measurement, a read that happened to be fresh rather than a mechanism. The guarantee now lives
     * inside the delete ({@link com.lightningpom.core.identity.UserStore#removeRolesUnlessLastOwner}), where the
     * engine decides against current values. The loop stays because it is the only probe that runs the invariant
     * through two real InnoDB transactions — and because deleting the condition from that statement makes this
     * one report a stranded tenant again.
     */
    @Test
    void twoOwnersRevokingThemselvesAtOnceCannotBothEmptyTheTenant() throws Exception {
        int rounds = 8;
        int stranded = 0;
        TenantId lastStranded = null;

        for (int round = 0; round < rounds; round++) {
            MockHttpSession admin = signIn(BOOTSTRAP_LOGIN, BOOTSTRAP_PASSWORD);
            String tenantId = createTenant(admin, "race " + RUN + "-" + round);
            TenantId tenant = new TenantId(UUID.fromString(tenantId));

            UUID other = UUID.randomUUID();
            users.save(
                    UserAccount.local(
                            other,
                            "mysql_race_" + RUN + "_" + round,
                            "Race Owner",
                            hasher.hash(("race-" + RUN + round).toCharArray()),
                            Instant.now()),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    Instant.now());
            enter(admin, tenantId);
            mvc.perform(post("/api/v1/tenants/members")
                            .session(admin)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"userId\":\"" + other + "\",\"roles\":[\"OWNER\"]}"))
                    .andExpect(status().isNoContent());

            Principal founder = new Principal(
                    JsonPath.read(
                            mvc.perform(get("/api/v1/session").session(admin))
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString(),
                            "$.id"),
                    tenant,
                    Set.of(Role.OWNER));
            Principal coOwner = new Principal(other.toString(), tenant, Set.of(Role.OWNER));

            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService both = Executors.newFixedThreadPool(2);
            try {
                Future<Boolean> first = both.submit(() -> attempt(ready, start, founder, founder.id(), tenant));
                Future<Boolean> second = both.submit(() -> attempt(ready, start, coOwner, coOwner.id(), tenant));
                ready.await(10, TimeUnit.SECONDS);
                start.countDown();
                boolean refusedFirst = first.get(30, TimeUnit.SECONDS);
                boolean refusedSecond = second.get(30, TimeUnit.SECONDS);

                int ownersLeft = activeOwners(users, tenant);
                // Pinned, not printed. The delete itself carries the condition now, so the second revoker's
                // statement finds one owner left and deletes nothing; before the condition moved into the
                // write, this same loop stranded 8 of 8 tenants. A guarantee that regresses silently is the
                // one outcome nobody should meet first in a production tenant that cannot add an owner back.
                assertTrue(
                        ownersLeft >= 1,
                        "round " + round
                                + ": a tenant was left with no owner who can sign in — the last-owner condition is"
                                + " not inside the delete");
                if (ownersLeft == 0) {
                    assertFalse(
                            refusedFirst || refusedSecond,
                            "round " + round + ": nobody was refused, yet the tenant lost both owners");
                    stranded++;
                    lastStranded = tenant;
                }
                assertTrue(
                        sequenced(audit.chainAfter(tenant, 0, 50)),
                        "round " + round + ": the chain must stay contiguous no matter who won");
            } finally {
                both.shutdownNow();
            }
        }

        System.out.println("[membership-race] rounds=" + rounds + " tenants left with zero owners=" + stranded
                + (lastStranded == null ? "" : " (last: " + lastStranded + ")"));
    }

    /**
     * The flag is a {@code TINYINT} here and an {@code INTEGER} on SQLite, and {@code membersIn} folds it out
     * of a joined row by positional index — a mapping right on one engine and silently wrong on the other is
     * invisible in every gate this module has, because the cluster reactor only touches InnoDB when somebody
     * supplies a server (HANDOFF §10). Pinned twice on purpose: once through the port, once through the
     * projection an owner actually reads on a screen.
     */
    @Test
    void theRosterCarriesTheRotationFlagOutOfInnoDB() throws Exception {
        MockHttpSession admin = signIn(BOOTSTRAP_LOGIN, BOOTSTRAP_PASSWORD);
        UUID owed = UUID.randomUUID();
        users.save(
                UserAccount.localAwaitingRotation(
                        owed,
                        "mysql_owed_" + RUN,
                        "Mysql Owed",
                        hasher.hash(("owed-" + RUN).toCharArray()),
                        Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OPERATOR),
                Instant.now());
        UUID settled = UUID.randomUUID();
        users.save(
                UserAccount.local(
                        settled,
                        "mysql_settled_" + RUN,
                        "Mysql Settled",
                        hasher.hash(("settled-" + RUN).toCharArray()),
                        Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OPERATOR),
                Instant.now());

        assertTrue(
                flagOf(users.membersIn(TenantId.STANDALONE), owed),
                "InnoDB says this one still signs in with the secret its administrator chose");
        assertFalse(
                flagOf(users.membersIn(TenantId.STANDALONE), settled),
                "and says this other one does not, out of the same SELECT");

        String roster = mvc.perform(
                        get("/api/v1/tenants/members?current=1&size=200").session(admin))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertTrue(viewOf(roster, owed), "the same two rows, now through the shipped view: " + roster);
        assertFalse(viewOf(roster, settled), "and the settled member is not swept up by it: " + roster);
    }

    /**
     * The statement this rests on, run against InnoDB: an administrator-chosen secret arriving on disk
     * as <em>still owing</em> the change. SQLite proves the Java maps the column; only a real engine proves the
     * {@code TINYINT} the migration created can carry the value the write put in it, in all three places the
     * flag is read from — the account row, the folded roster projection, and the login response an operator's
     * client sees.
     */
    @Test
    void anAdministratorResetOnInnoDBArrivesOwingTheChangeAgain() throws Exception {
        MockHttpSession admin = signIn(BOOTSTRAP_LOGIN, BOOTSTRAP_PASSWORD);
        String login = "mysql_rescued_" + RUN;
        String issued = "issued-" + RUN + "-1";
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + issued
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        UUID person = users.findByLogin(login).orElseThrow().id();

        MockHttpSession own = signIn(login, issued);
        mvc.perform(post("/api/v1/session/password")
                        .session(own)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + issued + "\",\"newPassword\":\"chosen-" + RUN + "-1\"}"))
                .andExpect(status().isNoContent());
        assertFalse(
                users.findById(person).orElseThrow().passwordChangeRequired(),
                "settled by their own rotation first, so what follows is the reset and not the create");

        String rescue = "rescued-" + RUN + "-1";
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + person + "\",\"password\":\"" + rescue + "\"}"))
                .andExpect(status().isNoContent());

        assertTrue(
                users.findById(person).orElseThrow().passwordChangeRequired(),
                "the row InnoDB holds says the secret is not theirs");
        assertTrue(flagOf(users.membersIn(TenantId.STANDALONE), person), "so does the folded roster read");
        String roster = mvc.perform(
                        get("/api/v1/tenants/members?current=1&size=200").session(admin))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertTrue(viewOf(roster, person), "and so does the shipped view: " + roster);

        mvc.perform(post("/api/v1/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"chosen-" + RUN + "-1\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + rescue + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordChangeRequired").value(true));
    }

    /**
     * The same race, reached through the status door, run on InnoDB for the same reason: the
     * question is what two concurrent writers see of each other, and only a real server has a second writer.
     *
     * <p>Two co-owners, each suspending the other. Rows and roles survive a suspension, so what is measured here
     * is not how many owner rows the tenant holds but how many of the people they name could still sign in —
     * which {@code activeOwners} reads off the roster, status included. Suspend both and the tenant keeps two
     * owner rows and nobody who can use them: a lockout that looks, from the membership table, exactly like a
     * healthy tenant.
     */
    @Test
    void twoCoOwnersSuspendingEachOtherAtOnceCannotBothEmptyTheTenant() throws Exception {
        int rounds = 8;
        int refusals = 0;

        for (int round = 0; round < rounds; round++) {
            MockHttpSession admin = signIn(BOOTSTRAP_LOGIN, BOOTSTRAP_PASSWORD);
            String tenantId = createTenant(admin, "suspend race " + RUN + "-" + round);
            TenantId tenant = new TenantId(UUID.fromString(tenantId));

            UUID other = UUID.randomUUID();
            users.save(
                    UserAccount.local(
                            other,
                            "mysql_suspend_race_" + RUN + "_" + round,
                            "Race Co-Owner",
                            hasher.hash(("suspend-" + RUN + round).toCharArray()),
                            Instant.now()),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    Instant.now());
            enter(admin, tenantId);
            mvc.perform(post("/api/v1/tenants/members")
                            .session(admin)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"userId\":\"" + other + "\",\"roles\":[\"OWNER\"]}"))
                    .andExpect(status().isNoContent());

            Principal founder = new Principal(
                    JsonPath.read(
                            mvc.perform(get("/api/v1/session").session(admin))
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString(),
                            "$.id"),
                    tenant,
                    Set.of(Role.OWNER));
            Principal coOwner = new Principal(other.toString(), tenant, Set.of(Role.OWNER));

            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService both = Executors.newFixedThreadPool(2);
            try {
                Future<Boolean> first = both.submit(() -> attemptSuspend(ready, start, founder, coOwner.id()));
                Future<Boolean> second = both.submit(() -> attemptSuspend(ready, start, coOwner, founder.id()));
                ready.await(10, TimeUnit.SECONDS);
                start.countDown();
                boolean refusedFirst = first.get(30, TimeUnit.SECONDS);
                boolean refusedSecond = second.get(30, TimeUnit.SECONDS);

                int usableOwnersLeft = (int) users.membersIn(tenant).stream()
                        .filter(member ->
                                member.roles().contains(Role.OWNER) && member.status() == UserAccount.Status.ACTIVE)
                        .count();
                // Exactly one survivor and exactly one refusal, rather than ">= 1": a guard that refused both
                // writers would also keep the tenant alive, and would make an account impossible to suspend —
                // a different bug, and one this loop would otherwise pass through.
                assertEquals(
                        1,
                        usableOwnersLeft,
                        "round " + round
                                + ": a tenant was left with no owner who can sign in, or both suspensions went"
                                + " through; refusedFirst=" + refusedFirst + " refusedSecond=" + refusedSecond);
                assertTrue(
                        refusedFirst ^ refusedSecond,
                        "round " + round
                                + ": exactly one of the two must have been refused — the suspend statement decides"
                                + " against current values, so the second writer finds nobody left and writes nothing");
                if (refusedFirst || refusedSecond) {
                    refusals++;
                }
                assertTrue(
                        sequenced(audit.chainAfter(tenant, 0, 50)),
                        "round " + round + ": the chain must stay contiguous no matter who won");
            } finally {
                both.shutdownNow();
            }
        }

        System.out.println("[status-guard-race] rounds=" + rounds + " tenants where the guard refused exactly one"
                + " of the two writers=" + refusals);
    }

    /**
     * The measurement that turned a documented caveat into a defect, now kept as the regression
     * test for the fix: two administrators standing in two <em>different</em> tenants, each suspending a
     * different co-owner of a third tenant they share. Both guards used to pass because both counted from a
     * snapshot taken before the other had committed, and the third tenant was stranded 8 rounds out of 8 —
     * zero owners who could sign in, owner rows all still present.
     *
     * <p>What changed is where the decision lives: the condition is inside the suspend statement's own
     * {@code WHERE}, so the engine evaluates it against current values and one of the two writes finds nothing
     * left to allow. Zero rows is the refusal, so this asserts the outcome the caveat said could not be
     * guaranteed: exactly one suspension lands, and the tenant nobody was standing in keeps an owner.
     */
    @Test
    void twoAdminsStandingApartCannotStrandTheTenantNeitherOneIsIn() throws Exception {
        int rounds = 8;
        int stranded = 0;
        int bothRefused = 0;

        for (int round = 0; round < rounds; round++) {
            MockHttpSession founder = signIn(BOOTSTRAP_LOGIN, BOOTSTRAP_PASSWORD);
            String founderId = JsonPath.read(
                    mvc.perform(get("/api/v1/session").session(founder))
                            .andReturn()
                            .getResponse()
                            .getContentAsString(),
                    "$.id");

            String tenantA = createTenant(founder, "apart A " + RUN + "-" + round);
            String tenantB = createTenant(founder, "apart B " + RUN + "-" + round);
            String shared = createTenant(founder, "apart C " + RUN + "-" + round);
            TenantId a = new TenantId(UUID.fromString(tenantA));
            TenantId b = new TenantId(UUID.fromString(tenantB));
            TenantId c = new TenantId(UUID.fromString(shared));

            UUID x = UUID.randomUUID();
            UUID y = UUID.randomUUID();
            users.save(
                    UserAccount.local(
                            x,
                            "apart_x_" + RUN + "_" + round,
                            "X",
                            hasher.hash(("x-" + RUN + round).toCharArray()),
                            Instant.now()),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    Instant.now());
            users.save(
                    UserAccount.local(
                            y,
                            "apart_y_" + RUN + "_" + round,
                            "Y",
                            hasher.hash(("y-" + RUN + round).toCharArray()),
                            Instant.now()),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    Instant.now());

            // X owns A and C, Y owns B and C. Each caller stands where their target is reachable, and neither
            // stands in C — which is the whole point.
            for (String[] grant : List.of(
                    new String[] {tenantA, x.toString()},
                    new String[] {shared, x.toString()},
                    new String[] {tenantB, y.toString()},
                    new String[] {shared, y.toString()})) {
                enter(founder, grant[0]);
                mvc.perform(post("/api/v1/tenants/members")
                                .session(founder)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"userId\":\"" + grant[1] + "\",\"roles\":[\"OWNER\"]}"))
                        .andExpect(status().isNoContent());
            }
            // The founder is an owner of C too, and a tenant with three owners cannot be emptied by two
            // suspensions: the precondition the probe is about has to be asserted, not described.
            enter(founder, shared);
            mvc.perform(post("/api/v1/tenants/members/revoke")
                            .session(founder)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"userId\":\"" + founderId + "\",\"roles\":[\"OWNER\"]}"))
                    .andExpect(status().isNoContent());
            assertEquals(
                    2,
                    activeOwners(users, c),
                    "round " + round + ": C must start with exactly the two owners this probe races");

            Principal inA = new Principal(founderId, a, Set.of(Role.OWNER));
            Principal inB = new Principal(founderId, b, Set.of(Role.OWNER));
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService both = Executors.newFixedThreadPool(2);
            try {
                Future<Boolean> first = both.submit(() -> attemptSuspend(ready, start, inA, x.toString()));
                Future<Boolean> second = both.submit(() -> attemptSuspend(ready, start, inB, y.toString()));
                ready.await(10, TimeUnit.SECONDS);
                start.countDown();
                boolean refusedX = first.get(60, TimeUnit.SECONDS);
                boolean refusedY = second.get(60, TimeUnit.SECONDS);

                int left = activeOwners(users, c);
                assertTrue(
                        left >= 1,
                        "round " + round + ": C was left with " + left
                                + " active owners — the condition is no longer inside the write");
                if (refusedX && refusedY) {
                    bothRefused++;
                }
                if (left == 0) {
                    stranded++;
                }
                assertTrue(
                        sequenced(audit.chainAfter(c, 0, 50)),
                        "round " + round + ": C's chain stays contiguous whatever the interleaving");
            } finally {
                both.shutdownNow();
            }
        }

        System.out.println(
                "[cross-tenant-read] rounds=" + rounds + " stranded=" + stranded + " bothRefused=" + bothRefused);
        assertEquals(0, stranded, "a shared tenant was stranded; the guard is per-tenant again");
    }

    private static int activeOwners(UserStore store, TenantId tenant) {
        return (int) store.membersIn(tenant).stream()
                .filter(member -> member.roles().contains(Role.OWNER) && member.status() == UserAccount.Status.ACTIVE)
                .count();
    }

    /** Runs one suspension against the clock; returns true when the use case refused it. */
    private boolean attemptSuspend(CountDownLatch ready, CountDownLatch start, Principal caller, String target) {
        ready.countDown();
        try {
            start.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            return true;
        }
        try {
            // The two attempts race on pool threads, and a ScopedValue does not cross that boundary; the
            // permit has to be named on the worker itself or the use case refuses before it reaches the
            // write this test is measuring.
            PermissionContext.legacyEntry(
                    "test.tenantMembership.suspend", () -> setAccountStatus.disable(caller, target, Instant.now()));
            return false;
        } catch (IllegalArgumentException _) {
            return true;
        }
    }

    /** Runs one revoke against the clock; returns true when the use case refused it. */
    private boolean attempt(
            CountDownLatch ready, CountDownLatch start, Principal caller, String userId, TenantId tenant) {
        ready.countDown();
        try {
            start.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            return true;
        }
        try {
            PermissionContext.legacyEntry(
                    "test.tenantMembership.revoke",
                    () -> revokeMembership.revoke(caller, userId, Set.of(Role.OWNER), Instant.now()));
            return false;
        } catch (IllegalArgumentException _) {
            return true;
        }
    }

    private List<String> actions(List<AuditChainEntry> chain) {
        return chain.stream().map(entry -> entry.event().action()).toList();
    }

    /**
     * True when the chain reads 1..n with no hole and no duplicate <em>and</em> each link names the hash of
     * the link before it. That linkage is the property a race in this shape could plausibly damage — two
     * writers taking a sequence from the same head is exactly the "fork the chain" case this guard exists
     * to remove — and unlike the revoke outcome it must hold whichever way the interleaving falls out.
     */
    private static boolean sequenced(List<AuditChainEntry> chain) {
        assertFalse(chain.isEmpty(), "a tenant with events has a non-empty chain");
        for (int index = 0; index < chain.size(); index++) {
            if (chain.get(index).seq() != index + 1) {
                return false;
            }
            if (index > 0
                    && !chain.get(index).prevHash().equals(chain.get(index - 1).hash())) {
                return false;
            }
        }
        return true;
    }

    private String createTenant(MockHttpSession session, String displayName) throws Exception {
        return JsonPath.read(
                mvc.perform(post("/api/v1/tenants")
                                .session(session)
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"displayName\":\"" + displayName + "\"}"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.tenant");
    }

    private void enter(MockHttpSession session, String tenantId) throws Exception {
        mvc.perform(post("/api/v1/tenants/select")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenantId + "\"}"))
                .andExpect(status().isOk());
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

    private static boolean flagOf(List<UserStore.TenantMember> members, UUID id) {
        return members.stream()
                .filter(member -> member.userId().equals(id))
                .findFirst()
                .orElseThrow()
                .passwordChangeRequired();
    }

    private static boolean viewOf(String roster, UUID id) {
        List<?> flags = JsonPath.read(roster, "$.records[?(@.id == '" + id + "')].passwordChangeRequired");
        assertFalse(flags.isEmpty(), "the member is not in the roster at all: " + roster);
        // Read out of a List, not char[]-cast: JsonPath.read is generic and its result has to be bound
        // before it is stringified.
        return Boolean.parseBoolean(String.valueOf(flags.getFirst()));
    }
}
