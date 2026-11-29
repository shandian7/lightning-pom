package com.lightningpom.controlplane.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.CreateTenantUseCase;
import com.lightningpom.core.usecase.SelectTenantUseCase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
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

/**
 * One session, two tenants, and the check that matters: after the switch, the requests answer about the other
 * tenant's data.
 *
 * <p>{@code SelectTenantUseCase} can be unit-tested against a fake store all day, and none of that proves the
 * delivery actually scopes anything — every use case takes its tenant from the {@code Principal} the filter
 * chain hands it, so the claim "this session now stands in tenant B" is only true if a later, ordinary
 * {@code GET /agents} sees tenant B's fleet and not the fleet it left behind. That is what this file is for,
 * and it is the reason the endpoint writes through {@code SecurityContextRepository} rather than keeping a
 * tenant in a session attribute of its own.
 *
 * <p>It also pins the two facts this slice exists to make reachable: a tenant can be founded, and its chain
 * starts at its own founding event.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=sre_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret"
        })
class TenantApiTest {

    /** Random per run: the file outlives the context, so a fixed name would carry the previous run's rows into this one. */
    private static final String DATABASE = "target/tenant-api-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    private static final String ADMIN = "sre_admin";
    private static final String ADMIN_SECRET = "first-operator-secret";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private AgentStore agents;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    @Autowired
    private AuditRecorder audit;

    @Autowired
    private SessionRegistry sessions;

    @Autowired
    private TenantStore tenants;

    @BeforeAll
    static void startFromAnEmptyDatabase() throws IOException {
        Files.deleteIfExists(Path.of("target/tenant-api-test.db"));
    }

    /**
     * The whole loop in one test, because the pieces are only meaningful in the order a person meets them:
     * found a tenant, see it in the list, stand in it, and then ask the fleet — which has to answer about the
     * tenant that is now current, and answer differently after switching back.
     */
    @Test
    void aSessionCanFoundATenantStepIntoItAndSeeThatTenantsFleet() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        AgentId home = enrollIn(TenantId.STANDALONE, "edge-home");

        String created = mvc.perform(post("/api/v1/tenants")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"plant two\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles[0]").value("OWNER"))
                // founding a tenant does not move the session anywhere
                .andExpect(jsonPath("$.current").value(false))
                .andReturn()
                .getResponse()
                .getContentAsString();
        String tenantId = JsonPath.read(created, "$.tenant");

        mvc.perform(post("/api/v1/tenants")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"plant two\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAME_TAKEN"));

        String listing = mvc.perform(get("/api/v1/tenants").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.tenant == '" + tenantId + "')].roles[0]")
                        .value("OWNER"))
                .andExpect(jsonPath("$.records[?(@.tenant == '" + TenantId.STANDALONE + "')].current")
                        .value(true))
                .andReturn()
                .getResponse()
                .getContentAsString();
        // Founding wrote the name into the registry; this is the surface that asks for it back, row by row of
        // the caller's own memberships.
        assertThat(JsonPath.<List<Object>>read(listing, "$.records[?(@.tenant == '" + tenantId + "')].displayName"))
                .containsExactly("plant two");
        // The bootstrapped tenant never got a tenant row, so it is answered as unnamed rather than given a label
        // nobody wrote - the difference between "no name on record" and a name is the whole point of the read.
        assertThat(JsonPath.<List<Object>>read(
                        listing, "$.records[?(@.tenant == '" + TenantId.STANDALONE + "')].displayName"))
                .singleElement()
                .isNull();

        mvc.perform(post("/api/v1/tenants/select")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenantId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current").value(true));

        mvc.perform(get("/api/v1/session").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenant").value(tenantId))
                .andExpect(jsonPath("$.roles[0]").value("OWNER"));

        mvc.perform(get("/api/v1/agents").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records").isEmpty());

        mvc.perform(post("/api/v1/tenants/select")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + TenantId.STANDALONE + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/agents").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].id").value(home.toString()));

        // The new tenant's chain begins with the act that created it: one event, in that tenant, from that
        // session. This is the per-tenant head (T9) meeting its first real second tenant.
        List<AuditChainEntry> founded = audit.chainAfter(new TenantId(UUID.fromString(tenantId)), 0, 10);
        assertEquals(2, founded.size(), "its first link is the founding, its second the switch into it");
        assertEquals(
                CreateTenantUseCase.ACTION,
                founded.getFirst().event().action(),
                "a brand-new tenant's chain starts at one, on its own head");
        assertEquals(SelectTenantUseCase.ACTION, founded.get(1).event().action());
        assertTrue(
                founded.getFirst().event().detail().contains("name=plant two"),
                founded.getFirst().event().detail());
    }

    /**
     * The registry row is moved, not re-created: the token survives {@code changeSessionId}, and the row's
     * tenant follows the Principal so a later revoke in the new tenant can find the session it must end.
     */
    @Test
    void switchingTenantMovesTheRegistryRowWithTheSession() throws Exception {
        String login = "switcher_" + UUID.randomUUID().toString().replace("-", "");
        String secret = "switcher-secret-long";
        UUID person = UUID.randomUUID();
        users.save(
                UserAccount.local(person, login, "Switcher", hasher.hash(secret.toCharArray()), Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OWNER),
                Instant.now());
        MockHttpSession session = signIn(login, secret);
        Instant since = Instant.now().minusSeconds(60);
        assertTrue(
                sessions.listInTenant(TenantId.STANDALONE, since).stream()
                        .anyMatch(row -> row.userId().equals(person)),
                "the login wrote its row in the tenant it entered");

        String tenantId = createTenant(session, "switch plant");
        enter(session, tenantId);

        assertTrue(
                sessions.listInTenant(new TenantId(UUID.fromString(tenantId)), since).stream()
                        .anyMatch(row -> row.userId().equals(person)),
                "the row follows the session into the tenant it now stands in");
        assertTrue(
                sessions.listInTenant(TenantId.STANDALONE, since).stream()
                        .noneMatch(row -> row.userId().equals(person)),
                "and the tenant it left no longer lists it");
        mvc.perform(get("/api/v1/session").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenant").value(tenantId));
    }

    /**
     * Adding a person is allowed only inside the tenant the session stands in, and the added person then has to
     * be able to reach it themselves. Both halves are asserted: a grant from the wrong tenant is a 403, and a
     * member who never had a role there can list it, enter it, and see <em>its</em> agents.
     */
    @Test
    void anOwnerAddsAPersonToTheTenantTheyStandInAndThatPersonCanEnterIt() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String tenantId = createTenant(admin, "plant three");
        enrollIn(new TenantId(UUID.fromString(tenantId)), "edge-abroad");

        UUID operator = UUID.randomUUID();
        users.save(
                UserAccount.local(
                        operator,
                        "plant_operator",
                        "Plant Operator",
                        hasher.hash("plant-operator-secret".toCharArray()),
                        Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OWNER),
                Instant.now());

        mvc.perform(post("/api/v1/tenants/select")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenantId + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(post("/api/v1/tenants/members")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + operator + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isNoContent());

        MockHttpSession planted = signIn("plant_operator", "plant-operator-secret");
        mvc.perform(get("/api/v1/tenants").session(planted))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.tenant == '" + tenantId + "')].roles[0]")
                        .value("OPERATOR"));

        mvc.perform(post("/api/v1/tenants/select")
                        .session(planted)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenantId + "\"}"))
                .andExpect(status().isOk());

        // An operator may read the fleet of the tenant they entered, but may not add anyone to it: the grant
        // endpoint takes its tenant from the session, and MANAGE_MEMBERSHIP is an owner action there.
        mvc.perform(get("/api/v1/agents").session(planted))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].name").value("edge-abroad"));

        mvc.perform(post("/api/v1/tenants/members")
                        .session(planted)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + UUID.randomUUID() + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("MANAGE_MEMBERSHIP")));
    }

    /**
     * T163: the same grant, naming the account the only way a tenant that has never met it can — by login
     * name. The id was never available here, and re-creating the account would be refused as a duplicate.
     */
    @Test
    void anOwnerAddsAPersonByLoginNameWhenNoIdIsAvailableHere() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String tenantId = createTenant(admin, "plant four");

        UUID operator = UUID.randomUUID();
        users.save(
                UserAccount.local(
                        operator,
                        "plant_login_operator",
                        "Plant Login Operator",
                        hasher.hash("plant-login-secret".toCharArray()),
                        Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OWNER),
                Instant.now());

        mvc.perform(post("/api/v1/tenants/select")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenantId + "\"}"))
                .andExpect(status().isOk());

        mvc.perform(post("/api/v1/tenants/members")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"plant_login_operator\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/tenants/members").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.loginName == 'plant_login_operator')].roles[0]")
                        .value("OPERATOR"));
    }

    @Test
    void aGrantThatNamesNoKnownLoginOrNamesTwoThingsIsABadRequest() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(post("/api/v1/tenants/members")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"nobody_here\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("login name")));

        mvc.perform(post("/api/v1/tenants/members")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + UUID.randomUUID() + "\",\"loginName\":\"someone\","
                                + "\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("exactly one")));

        // Revoking still names an id only: the roster already shows the id of everyone it can revoke.
        mvc.perform(post("/api/v1/tenants/members/revoke")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"someone\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("userId is required")));
    }

    /** A suspended tenant blocks work, but not the narrow routes needed to leave it safely. */
    @Test
    void aSuspendedCurrentTenantStillAllowsTheUserToListAndSwitchBack() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String tenantId = createTenant(admin, "suspended recovery");
        enter(admin, tenantId);
        TenantId suspended = TenantId.parse(tenantId);
        tenants.setStatus(suspended, TenantStatus.SUSPENDED);

        mvc.perform(get("/api/v1/session").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenant").value(tenantId));
        mvc.perform(get("/api/v1/tenants").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.tenant == '" + tenantId + "')].status")
                        .value(hasItem("SUSPENDED")));
        mvc.perform(get("/api/v1/agents").session(admin))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("TENANT_SUSPENDED"));

        mvc.perform(post("/api/v1/tenants/select")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + TenantId.STANDALONE + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/tenants/select")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenantId + "\"}"))
                .andExpect(status().isForbidden());
    }

    /**
     * A switch is not a claim. Naming a tenant the account has no role in is refused with the same shape as
     * every other authorization refusal, and the session keeps working where it was — a refused request must
     * never half-apply a tenant change.
     */
    @Test
    void selectingATenantWithNoRoleInItRefusesAndLeavesTheSessionWhereItWas() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String stranger = UUID.randomUUID().toString();

        mvc.perform(post("/api/v1/tenants/select")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + stranger + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("no role")));

        mvc.perform(get("/api/v1/session").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenant").value(TenantId.STANDALONE.toString()));

        mvc.perform(post("/api/v1/tenants/select")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + TenantId.STANDALONE + "\"}"))
                // a write without a CSRF token never reaches the use case
                .andExpect(status().isForbidden());

        // A body without a tenant is refused while it is still being read: the record checks itself in its
        // constructor, so the request never reaches the use case. It used to answer the flat "request body
        // could not be read" here, which told the caller nothing about a field it had in fact just evaluated
        // and rejected; the advice now lets that sentence through (`T37`), and this is the case that shows it.
        mvc.perform(post("/api/v1/tenants/select")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("tenant is required")));
    }

    /**
     * An observer reads, and a tenant switch is not a read: it is the one operation that changes what a session
     * can reach, and it is refused before any of that is considered.
     */
    @Test
    void anObserverCannotFoundATenantEither() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        UUID viewer = UUID.randomUUID();
        users.save(
                UserAccount.local(
                        viewer, "viewer", "Viewer", hasher.hash("viewer-secret-long".toCharArray()), Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OBSERVER),
                Instant.now());
        MockHttpSession observer = signIn("viewer", "viewer-secret-long");

        mvc.perform(get("/api/v1/tenants").session(observer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.tenant == '" + TenantId.STANDALONE + "')].roles[0]")
                        .value("OBSERVER"));

        mvc.perform(post("/api/v1/tenants")
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"not yours\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("CREATE_TENANT")));
    }

    @Test
    void anAnonymousTenantListIsChallenged() throws Exception {
        mvc.perform(get("/api/v1/tenants")).andExpect(status().isUnauthorized());
    }

    /**
     * The promise {@code T205} makes: a revoke ends the sessions standing in that tenant, and the next request
     * carrying one is refused. Before the registry existed the same test had to assert the opposite, because
     * the session's {@code Principal} was the only place the roles lived.
     *
     * <p>Both halves are asserted: the old session is gone, and a fresh login builds the reduced role set. Only
     * the first would prove a row was deleted; only the second would not prove the old browser was refused.
     */
    @Test
    void aRevokedRoleEndsTheSessionStandingInThatTenant() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String tenantId = createTenant(admin, "plant four revoke");
        enter(admin, tenantId);
        UUID person = UUID.randomUUID();
        users.save(
                UserAccount.local(
                        person,
                        "plant_member",
                        "Plant Member",
                        hasher.hash("plant-member-secret".toCharArray()),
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

        MockHttpSession member = signIn("plant_member", "plant-member-secret");
        mvc.perform(post("/api/v1/tenants/select")
                        .session(member)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenantId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles").value(containsInAnyOrder("OBSERVER", "OPERATOR")));

        mvc.perform(post("/api/v1/tenants/members/revoke")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + person + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/session").session(member)).andExpect(status().isUnauthorized());

        MockHttpSession again = signIn("plant_member", "plant-member-secret");
        mvc.perform(post("/api/v1/tenants/select")
                        .session(again)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenantId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles").value(hasSize(1)))
                .andExpect(jsonPath("$.roles[0]").value("OBSERVER"));

        mvc.perform(get("/api/v1/session").session(again))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles").value(hasItem("OBSERVER")))
                .andExpect(jsonPath("$.roles").value(not(hasItem("OPERATOR"))));
    }

    /**
     * Refusing to strand a tenant with no owner is a 400, not a 403: the caller does hold MANAGE_MEMBERSHIP
     * here, and the state is what rejects the request. Reporting it as a permission failure would send the
     * one person who could fix it looking for a permission they already have.
     */
    @Test
    void theLastOwnerCannotRevokeTheirOwnOwnershipAndIsToldTheStateIsTheProblem() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String tenantId = createTenant(admin, "plant five");
        enter(admin, tenantId);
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
                .andExpect(jsonPath("$.error").value(containsString("last owner")));

        mvc.perform(get("/api/v1/tenants").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.tenant == '" + tenantId + "')].roles[0]")
                        .value("OWNER"));
    }

    /**
     * A revoke of a role nobody holds is refused rather than reported as done, an operator may not decide
     * membership at all, and a revoke without a CSRF token stops before the store.
     */
    @Test
    void aMistakenRevokeIsRefusedAndAnOperatorOrAMissingTokenNeverReachesTheStore() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String tenantId = createTenant(admin, "plant six");
        UUID operator = UUID.randomUUID();
        users.save(
                UserAccount.local(
                        operator,
                        "plant_ops",
                        "Plant Ops",
                        hasher.hash("plant-ops-secret".toCharArray()),
                        Instant.now()),
                TenantId.STANDALONE,
                Set.of(Role.OWNER),
                Instant.now());

        enter(admin, tenantId);
        mvc.perform(post("/api/v1/tenants/members")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + operator + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isNoContent());

        MockHttpSession ops = signIn("plant_ops", "plant-ops-secret");
        enter(ops, tenantId);
        mvc.perform(post("/api/v1/tenants/members/revoke")
                        .session(ops)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + operator + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(containsString("MANAGE_MEMBERSHIP")));

        mvc.perform(post("/api/v1/tenants/members/revoke")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + operator + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isForbidden());

        mvc.perform(post("/api/v1/tenants/members/revoke")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + operator + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("holds none")));

        mvc.perform(get("/api/v1/tenants").session(ops))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.tenant == '" + tenantId + "')].roles[0]")
                        .value("OPERATOR"));
    }

    /**
     * The loop {@code T8c} opened and {@code T8k} closes: take somebody's last role and they leave the roster,
     * which was the only place an owner could read a user id from — so the grant route that could have put them
     * back had nothing to call it with. This walks it in the order an operator would, and finishes on the hop
     * that matters: the id this list prints is accepted by {@code POST /tenants/members}.
     */
    @Test
    void aPersonWhoLeftTheTenantIsFoundAgainAndPutBack() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String tenantId = createTenant(admin, "come back");
        enter(admin, tenantId);

        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"went_away\",\"password\":\"went-away-secret\","
                                + "\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated());
        String left = rosterIdOf(admin, "went_away");

        mvc.perform(post("/api/v1/tenants/members/revoke")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + left + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isNoContent());

        // Gone from where an owner normally looks.
        assertFalse(
                rosterNames(admin).contains("went_away"),
                "the last role is gone, so the roster is no longer a source for this id");

        String former = mvc.perform(get("/api/v1/tenants/members/former").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.complete").value(true))
                .andExpect(jsonPath("$.members[0].loginName").value("went_away"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertEquals(
                left,
                JsonPath.read(former, "$.members[0].id"),
                "the id in this list is the id the grant route takes — that is the whole slice: " + former);

        mvc.perform(post("/api/v1/tenants/members")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + left + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isNoContent());

        assertTrue(rosterNames(admin).contains("went_away"), "and they are back in the roster");
        mvc.perform(get("/api/v1/tenants/members/former").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members").value(Matchers.empty()));
    }

    /**
     * The route is a lookup of this tenant's own departures, not a search of the account table. Two assertions
     * say that in the two ways it could be broken: somebody who was never here does not appear, and the leavers
     * of a tenant you do not stand in do not either. Without both, "who left" would be one step from "who is
     * on the box", which is the question every other door in this delivery refuses to answer.
     */
    @Test
    void theFormerListNamesOnlyPeopleThisTenantActuallyRemoved() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        String elsewhere = createTenant(admin, "the other one");
        enter(admin, elsewhere);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"never_here\",\"password\":\"never-here-secret\","
                                + "\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated());
        String leftElsewhere = rosterIdOf(admin, "never_here");
        mvc.perform(post("/api/v1/tenants/members/revoke")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + leftElsewhere + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isNoContent());

        // Step back into the tenant that never removed anybody.
        enter(admin, TenantId.STANDALONE.toString());
        String former = mvc.perform(get("/api/v1/tenants/members/former").session(admin))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertTrue(
                ((List<?>) JsonPath.read(former, "$.members")).isEmpty(),
                "a person another tenant let go is not this tenant's to find: " + former);
        assertFalse(former.contains(leftElsewhere), "and the id does not leak through the response either: " + former);
    }

    /**
     * The same permission reads "who is here" and "who was here" — so a role that cannot read the roster cannot
     * read this either, and a deployment cannot grant the list of people somebody used to have while
     * withholding the people they have.
     */
    @Test
    void anOperatorCannotReadWhoLeftEither() throws Exception {
        MockHttpSession admin = signIn(ADMIN, ADMIN_SECRET);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"left_the_box\",\"password\":\"left-secret-1\","
                                + "\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"staying_operator\",\"password\":\"staying-secret-1\","
                                + "\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());

        mvc.perform(post("/api/v1/tenants/members/revoke")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + rosterIdOf(admin, "left_the_box") + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/tenants/members/former").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members[0].loginName").value("left_the_box"));
        mvc.perform(get("/api/v1/tenants/members/former")).andExpect(status().isUnauthorized());

        // Rotated first, so the 403 below comes from the authorization layer and not from the rotation gate.
        MockHttpSession operator = signIn("staying_operator", "staying-secret-1");
        mvc.perform(post("/api/v1/session/password")
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"staying-secret-1\",\"newPassword\":\"operator-chosen-1\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/tenants/members/former").session(operator))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error", containsString("READ_MEMBERSHIP")));
    }

    private List<String> rosterNames(MockHttpSession session) throws Exception {
        String roster = mvc.perform(get("/api/v1/tenants/members").session(session))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        List<String> names = new ArrayList<>();
        for (Object row : (List<?>) JsonPath.read(roster, "$.records")) {
            Object name = JsonPath.read(row, "$.loginName");
            names.add(String.valueOf(name));
        }
        return names;
    }

    private String rosterIdOf(MockHttpSession session, String loginName) throws Exception {
        String roster = mvc.perform(get("/api/v1/tenants/members").session(session))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        for (Object row : (List<?>) JsonPath.read(roster, "$.records")) {
            // Bound to Object before stringifying: JsonPath.read is generic, and passed straight into
            // String.valueOf it infers char[] and throws a ClassCastException on a String value.
            Object name = JsonPath.read(row, "$.loginName");
            if (loginName.equals(String.valueOf(name))) {
                Object id = JsonPath.read(row, "$.id");
                return String.valueOf(id);
            }
        }
        throw new AssertionError(loginName + " is not in the roster: " + roster);
    }

    private void enter(MockHttpSession session, String tenantId) throws Exception {
        mvc.perform(post("/api/v1/tenants/select")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tenant\":\"" + tenantId + "\"}"))
                .andExpect(status().isOk());
    }

    private String createTenant(MockHttpSession admin, String displayName) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/tenants")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"" + displayName + "\"}"))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.tenant");
    }

    private AgentId enrollIn(TenantId tenant, String name) {
        AgentId id = AgentId.random();
        Instant now = Instant.now();
        agents.save(new AgentRecord(id, tenant, name, "key-" + name, "1.0.0", now, now, null));
        assertThat(agents.list(tenant)).extracting(AgentRecord::name).contains(name);
        return id;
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
