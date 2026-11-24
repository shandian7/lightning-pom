package com.lightningpom.controlplane.controller;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.usecase.SetAccountStatusUseCase;
import java.util.List;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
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
 * The account door as an operator walks through it.
 *
 * <p>The use case existed nowhere in the delivery before this: {@code UserStore.save} had one production
 * caller, the bootstrap runner, and that runner refuses once any account exists. So every HTTP-level promise
 * about members and tenants was about a second person who could not be created by any shipped endpoint — the
 * tests were green because they built that person through an assembled object. These tests therefore end where
 * the promise has to end: the created person signs in through the same HTTP surface and sees the tenant they
 * were created into.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=provisioner",
            "lightningpom.security.bootstrap-admin-password=provisioner-secret-1"
        })
class UserApiTest {

    /**
     * Its own database, by name and per run: the bootstrap runner creates the first account and refuses
     * afterwards, so a file shared with another test class would mean this one passes only when it happens to
     * run first.
     */
    private static final String DATABASE = "target/user-api-test-" + UUID.randomUUID() + ".db";

    private static final String ADMIN = "provisioner";
    private static final String ADMIN_SECRET = "provisioner-secret-1";
    private static final String NEW_SECRET = "second-person-secret";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private UserStore users;

    private MockHttpSession admin;

    @BeforeEach
    void signInTheProvisioner() throws Exception {
        admin = signIn(ADMIN, ADMIN_SECRET);
    }

    @Test
    void aPersonCreatedHereRotatesItsPasswordAndThenSignsInHere() throws Exception {
        String login = "ops." + UUID.randomUUID().toString().substring(0, 8);

        MvcResult created = mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.loginName").value(login))
                .andExpect(jsonPath("$.roles").value(Matchers.contains("OPERATOR")))
                .andReturn();

        String body = created.getResponse().getContentAsString();
        assertFalse(
                body.contains(NEW_SECRET),
                "a creation response that echoes the secret turns every log into a credential store: " + body);
        assertFalse(
                body.contains("password"), "the field itself has no reason to be present, not even as null: " + body);

        MockHttpSession person = signInAndRotate(login, NEW_SECRET, "chosen-by-them-1");
        mvc.perform(get("/api/v1/tenants").session(person))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].tenant").value(Matchers.notNullValue()))
                .andExpect(jsonPath("$.records[0].roles").value(Matchers.contains("OPERATOR")));
    }

    @Test
    void theCreationIsOnTheChainWithoutTheSecret() throws Exception {
        String login = "audit." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"displayName\":\"Audited Person\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isCreated());

        String chain = chain();
        assertTrue(
                chain.contains("identity.user.create")
                        && chain.contains("user/" + login)
                        && chain.contains("role=OWNER"),
                "the chain has to say who was created and with what role: " + chain);
        assertFalse(chain.contains(NEW_SECRET), "and never the initial password: " + chain);
    }

    @Test
    void anAnonymousCallerCannotOpenTheDoor() throws Exception {
        mvc.perform(post("/api/v1/users")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"stranger\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aPostWithoutCsrfCreatesNobody() throws Exception {

        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"no.csrf\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isForbidden());
        assertFalse(exists("no.csrf"), "the token is checked before anything is written");
    }

    @Test
    void anOperatorMayNotMintCredentials() throws Exception {
        String login = "operator." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());

        // Rotated first: without that, the 403 below would be the rotation guard refusing, not the
        // authorization layer, and this test would pass while proving nothing.
        MockHttpSession operator = signInAndRotate(login, NEW_SECRET, "operator-chosen-1");
        mvc.perform(post("/api/v1/users")
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"one.more\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void aRefusedRequestLeavesNoAccountBehind() throws Exception {

        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"weak.person\",\"password\":\"short\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("12")));
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"-bad.name\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"no.roles\",\"password\":\"" + NEW_SECRET + "\",\"roles\":[]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"not.a.role\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"SUPERUSER\"]}"))
                .andExpect(status().isBadRequest());

        for (String refused : List.of("weak.person", "no.roles", "not.a.role")) {
            assertFalse(exists(refused), "a request this surface refused must not leave a row: " + refused);
        }
    }

    @Test
    void aTakenLoginNameIsAConflictAndBurnsNoSecondChainRecord() throws Exception {
        String login = "once.only." + UUID.randomUUID().toString().substring(0, 6);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isCreated());

        MvcResult second = mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error", containsString(login)))
                .andReturn();

        String chain = chain();
        assertEquals(
                1,
                occurrences(chain, "user/" + login),
                "and no second chain record either: " + second.getResponse().getContentAsString());
    }

    @Test
    void theCreatedPersonSeesExactlyTheTenantTheyWereMadeIn() throws Exception {
        String login = "peer." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated());

        MockHttpSession person = signInAndRotate(login, NEW_SECRET, "peer-chosen-1");
        // One membership in, one row out: the tenant list is keyed by the caller, not by the deployment, and
        // the tenant they were made in is the one their new session is standing in.
        mvc.perform(get("/api/v1/tenants").session(person))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records", Matchers.hasSize(1)))
                .andExpect(jsonPath("$.records[0].tenant").value(TenantId.STANDALONE.toString()))
                .andExpect(jsonPath("$.records[0].roles[0]").value("OBSERVER"))
                .andExpect(jsonPath("$.records[0].current").value(true));

        // The provisioner's own list is the counter-proof: the new account is not a tenant, and the new
        // person's existence does not widen anybody else's view.
        mvc.perform(get("/api/v1/tenants").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.tenant == '" + TenantId.STANDALONE + "')].roles[0]")
                        .value("OWNER"));
    }

    /**
     * The hole {@code T8d} opened, closed: an administrator setting somebody's first password is only
     * survivable if that person can replace it. The assertions run in the order an operator would do them,
     * and the last one is the boundary stated as behaviour rather than as prose — a change here does not
     * sign anybody out.
     */
    @Test
    void aPersonCanReplaceTheSecretTheirAdministratorChose() throws Exception {
        String login = "rotate." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());

        MockHttpSession person = signInExpecting(login, NEW_SECRET, true);
        String rotatedSecret = "a-rotation-secret-2";

        mvc.perform(post("/api/v1/session/password")
                        .session(person)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"not-the-password\",\"newPassword\":\"" + rotatedSecret + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/session/password")
                        .session(person)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + NEW_SECRET + "\",\"newPassword\":\"short\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/session/password")
                        .session(person)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + NEW_SECRET + "\",\"newPassword\":\"" + rotatedSecret + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/session/password")
                        .session(person)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"newPassword\":\"" + rotatedSecret + "\"}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/v1/session/password")
                        .session(person)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + NEW_SECRET + "\",\"newPassword\":\"" + rotatedSecret + "\"}"))
                .andExpect(status().isNoContent());

        MockHttpSession staleAttempt = new MockHttpSession();
        mvc.perform(post("/api/v1/login")
                        .session(staleAttempt)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET + "\"}"))
                .andExpect(status().isUnauthorized());
        signIn(login, rotatedSecret);

        mvc.perform(get("/api/v1/tenants").session(person)).andExpect(status().isOk());

        String chain = chain();
        assertTrue(chain.contains("identity.password.change"), "the rotation is on the chain: " + chain);
        assertFalse(
                chain.contains(rotatedSecret) || chain.contains(NEW_SECRET),
                "and carries neither the old secret nor the new one: " + chain);
    }

    @Test
    void anAnonymousCallerCannotRotateAnything() throws Exception {
        mvc.perform(post("/api/v1/session/password")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + NEW_SECRET + "\",\"newPassword\":\"whatever-12345\"}"))
                .andExpect(status().isUnauthorized());
    }

    /**
     * The whole point of the requirement: an account whose password came from an administrator can sign in, and
     * can then do nothing except replace it. The last two assertions are the other half — the operator who
     * chose their own secret at boot is not put through this, and the lift happens on the live account rather
     * than on the next login.
     */
    @Test
    void anAccountBuiltFromAnAdminsPasswordCanDoNothingUntilItChangesThatPassword() throws Exception {
        String login = "gated." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());

        MockHttpSession person = signInExpecting(login, NEW_SECRET, true);
        mvc.perform(get("/api/v1/session").session(person))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordChangeRequired").value(true));

        mvc.perform(get("/api/v1/tenants").session(person)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/agents").session(person)).andExpect(status().isForbidden());

        String rotated = "chosen-by-the-person-1";
        mvc.perform(post("/api/v1/session/password")
                        .session(person)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + NEW_SECRET + "\",\"newPassword\":\"" + rotated + "\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/session").session(person))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordChangeRequired").value(false));
        mvc.perform(get("/api/v1/tenants").session(person)).andExpect(status().isOk());

        // The bootstrap operator typed their own secret into an environment variable; putting them through a
        // forced rotation would be friction with no adversary behind it.
        mvc.perform(get("/api/v1/session").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordChangeRequired").value(false));
    }

    @Test
    void theIdTheMemberListShowsIsTheIdRevokeAsksFor() throws Exception {
        String login = "revoked." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\",\"OBSERVER\"]}"))
                .andExpect(status().isCreated());

        MvcResult listed = mvc.perform(get("/api/v1/tenants/members").session(admin))
                .andExpect(status().isOk())
                .andReturn();
        String roster = listed.getResponse().getContentAsString();
        assertFalse(
                roster.contains(NEW_SECRET),
                "a roster gets read on a screen and pasted into tickets; it must not carry secrets: " + roster);

        String personId = null;
        for (Object row : (List<?>) JsonPath.read(roster, "$.records")) {
            // Bound to Object before stringifying: JsonPath.read is generic, and passed straight into
            // String.valueOf it infers char[] and throws a ClassCastException on a String value.
            Object name = JsonPath.read(row, "$.loginName");
            if (login.equals(String.valueOf(name))) {
                Object id = JsonPath.read(row, "$.id");
                personId = String.valueOf(id);
            }
        }
        assertNotNull(
                personId,
                "the person just created has to be findable in the list, otherwise the list " + "answers nothing: "
                        + roster);

        mvc.perform(post("/api/v1/tenants/members/revoke")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/tenants/members").session(admin))
                .andExpect(jsonPath("$.records[?(@.id == '" + personId + "')].roles[0]")
                        .value("OPERATOR"));
    }

    /**
     * The roster is the only place an owner can learn that somebody in their tenant still signs in with a
     * password they did not choose: {@code /session} reports the flag for the caller's own account, and an owner
     * cannot open anybody else's session. Both sides are pinned in one read — a person who owes a rotation and
     * the bootstrap operator who chose their own secret — because a flag stamped onto the whole roster would
     * pass a test that only looked for {@code true}.
     */
    @Test
    void theRosterShowsWhoIsStillOnSomebodyElsesPassword() throws Exception {
        String login = "roster." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());

        String roster = roster();
        assertTrue(
                passwordChangeRequiredOf(roster, login),
                "a person created here is on a password the administrator chose: " + roster);
        assertFalse(
                passwordChangeRequiredOf(roster, ADMIN),
                "and the operator who typed their own secret at boot is not swept up by it: " + roster);

        signInAndRotate(login, NEW_SECRET, "roster-chosen-1");

        assertFalse(
                passwordChangeRequiredOf(roster(), login),
                "the rotation lifts the flag in the owner's view too, not only in the person's own session");
    }

    @Test
    void anOperatorCannotReadWhoElseIsInTheTenant() throws Exception {
        String login = "peeker." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());

        MockHttpSession operator = signInAndRotate(login, NEW_SECRET, "peeker-chosen-1");
        mvc.perform(get("/api/v1/tenants/members").session(operator)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/tenants/members")).andExpect(status().isUnauthorized());
    }

    /**
     * The rescue route, walked end to end in the order a locked-out person and their administrator would meet
     * it: created, rotated, forgot, reset, and <em>back behind the gate</em>. That last step is the slice. A
     * reset that produced a settled credential would give the account a password the administrator knows and
     * tell it nothing further was needed, which is {@code T8g} undone by the route meant to save people from
     * it — so the assertions here are the ones that would go red first if the write used the wrong statement.
     */
    @Test
    void aResetPutsThePersonBackBehindTheGateTheyCameFrom() throws Exception {
        String login = "locked." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());

        signInAndRotate(login, NEW_SECRET, "they-chose-this-one");
        String personId = rosterIdOf(login);
        String rescue = "the-admins-new-one";

        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"" + rescue + "\"}"))
                .andExpect(status().isNoContent());

        // The secret they had chosen is dead, and the one the administrator typed gets them in — as a gated
        // session, which is the whole point.
        mvc.perform(post("/api/v1/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"they-chose-this-one\"}"))
                .andExpect(status().isUnauthorized());
        MockHttpSession rescued = signInExpecting(login, rescue, true);
        mvc.perform(get("/api/v1/agents").session(rescued)).andExpect(status().isForbidden());

        assertTrue(
                passwordChangeRequiredOf(roster(), login),
                "the roster shows the debt again, so the owner can see they created it");
        mvc.perform(get("/api/v1/session").session(rescued))
                .andExpect(jsonPath("$.passwordChangeRequired").value(true));

        mvc.perform(post("/api/v1/session/password")
                        .session(rescued)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + rescue + "\",\"newPassword\":\"they-chose-again-1\"}"))
                .andExpect(status().isNoContent());
        assertFalse(
                passwordChangeRequiredOf(roster(), login),
                "until they replace it, and then the owner's view stops saying so");
        mvc.perform(get("/api/v1/agents").session(rescued)).andExpect(status().isOk());
    }

    @Test
    void aResetRecordsWhoDidItWithoutRecordingTheSecret() throws Exception {
        String login = "recorded." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        String personId = rosterIdOf(login);
        String rescue = "a-rescued-secret-1";

        MvcResult answered = mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"" + rescue + "\"}"))
                .andExpect(status().isNoContent())
                .andReturn();
        assertEquals(
                "",
                answered.getResponse().getContentAsString(),
                "204 with nothing back: echoing a fresh password would put it in a browser history");

        String chain = chain();
        assertTrue(
                chain.contains("identity.password.reset") && chain.contains("user/" + personId),
                "the chain has to say whose credential moved, and separately from a self-change: " + chain);
        assertFalse(chain.contains(rescue) || chain.contains(NEW_SECRET), "and never either password: " + chain);
    }

    @Test
    void anOperatorMayNotHandOutPasswords() throws Exception {
        String peer = "reset.peer." + UUID.randomUUID().toString().substring(0, 6);
        String login = "reset.op." + UUID.randomUUID().toString().substring(0, 6);
        for (String created : List.of(peer, login)) {
            mvc.perform(post("/api/v1/users")
                            .session(admin)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"loginName\":\"" + created + "\",\"password\":\"" + NEW_SECRET
                                    + "\",\"roles\":[\"OPERATOR\"]}"))
                    .andExpect(status().isCreated());
        }

        // Rotated first, or the 403 below would be the rotation guard and this would pass for the wrong reason.
        MockHttpSession operator = signInAndRotate(login, NEW_SECRET, "operator-may-not-1");
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + rosterIdOf(peer) + "\",\"password\":\"a-handout-secret\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error", containsString("RESET_MEMBER_PASSWORD")));

        assertTrue(
                passwordChangeRequiredOf(roster(), peer),
                "and the peer is still on the password the administrator chose, because nothing was written");
    }

    /**
     * The decision {@code T8g} already made, applied to the new door: an account whose own password is still
     * somebody else's may not hand out passwords. Adding this route to the guard's allow-list would have been
     * the tempting fix for "how does a new owner reset a colleague", and it would let an unrotated account
     * widen the exact state the gate exists to close.
     */
    @Test
    void anAccountThatOwesARotationMayNotResetAnybody() throws Exception {
        String boss = "unrotated.boss." + UUID.randomUUID().toString().substring(0, 6);
        String helper = "unrotated.helper." + UUID.randomUUID().toString().substring(0, 6);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + boss + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + helper + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated());

        MockHttpSession bossSession = signInExpecting(boss, NEW_SECRET, true);
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(bossSession)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + rosterIdOf(helper) + "\",\"password\":\"a-handout-secret\"}"))
                .andExpect(status().isForbidden());

        // Since T209 the rotation ends every other session of the account, so the session that made the
        // change is the one that keeps working - the one that proved the current password.
        MockHttpSession rotated = signInAndRotate(boss, NEW_SECRET, "boss-chose-this-1");
        // Same caller, same request, one rotation later: the refusal above was the gate, and it is the only
        // thing that was standing in the way.
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(rotated)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + rosterIdOf(helper) + "\",\"password\":\"a-handout-secret\"}"))
                .andExpect(status().isNoContent());
    }

    @Test
    void theAdminDoorRefusesToChangeItsOwnCallersPassword() throws Exception {
        String personId = rosterIdOf(ADMIN);
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"self-inflicted-1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("/api/v1/session/password")));

        // The refusal is not cosmetic: the self-reset would have locked the only administrator out from behind
        // a gate it could not open again.
        signIn(ADMIN, ADMIN_SECRET);
    }

    /**
     * An id that is not in this tenant is refused with a sentence about tenants rather than one about existence
     * — the roster only ever shows the caller's own tenant, so this route must not become the place where
     * somebody learns who else is on the box. The two questions getting one answer is pinned against the store
     * in {@code ResetMemberPasswordUseCaseTest}; here it is pinned as the text an operator actually reads.
     */
    @Test
    void anIdOutsideThisTenantIsRefusedWithoutSayingWhetherItExists() throws Exception {
        int recorded = occurrences(chain(), "identity.password.reset");
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + UUID.randomUUID() + "\",\"password\":\"a-rescued-secret-1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("holds a role in the tenant you are standing in")));

        // Counted, not searched for: every test in this class shares one chain, so "absent" is not a claim
        // this file can make — only "this refusal added nothing" is.
        assertEquals(recorded, occurrences(chain(), "identity.password.reset"), "a refused reset records nothing");
    }

    @Test
    void aWeakOrUnprotectedResetRequestChangesNobody() throws Exception {
        String login = "weak.target." + UUID.randomUUID().toString().substring(0, 6);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        String personId = rosterIdOf(login);

        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"short\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("12")));
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"long-enough-secret\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"long-enough-secret\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/users/password/reset")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"long-enough-secret\"}"))
                .andExpect(status().isUnauthorized());

        // Every request above was refused, so the secret the person was created with still works.
        signInExpecting(login, NEW_SECRET, true);
    }

    /**
     * The state {@code T8f} and the login path have refused since the first commit, with no route that could
     * put it on an account. Walked in the order an operator would: suspend, find the person locked out, put
     * them back, find them working again — and in the middle, the two things that must hold: the roster says
     * which members are suspended (it already carried the status, and now something can set it), and the
     * person's password survives both writes untouched.
     */
    @Test
    void aSuspendedPersonIsLockedOutUntilAPeerPutsThemBack() throws Exception {
        String login = "suspended." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        String chosen = "they-chose-this-" + UUID.randomUUID().toString().substring(0, 4);
        MockHttpSession person = signInAndRotate(login, NEW_SECRET, chosen);
        String personId = rosterIdOf(login);

        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isNoContent());
        assertEquals(
                "DISABLED",
                statusInRoster(login),
                "the roster is where an owner sees who is stopped, and it carried this column before anything "
                        + "could set it");

        mvc.perform(post("/api/v1/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + chosen + "\"}"))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/v1/users/enable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isNoContent());
        assertEquals("ACTIVE", statusInRoster(login));
        signIn(login, chosen);

        String chain = chain();
        assertTrue(
                chain.contains(SetAccountStatusUseCase.DISABLE_ACTION)
                        && chain.contains(SetAccountStatusUseCase.ENABLE_ACTION),
                "both directions are their own record, so 'who did I suspend' is one search token: " + chain);
        assertFalse(chain.contains(chosen) || chain.contains(NEW_SECRET), "and neither carries a password: " + chain);
    }

    /**
     * The id the roster shows is text on the wire and has to be a UUID below it. A malformed one is refused in
     * the words every user id uses, before any store is asked: an id that cannot be read is not a tenant answer,
     * and it is a 400 rather than a 500.
     */
    @Test
    void aUserIdThatIsNotAUuidIsRefusedByTheAccountRoutes() throws Exception {
        for (String route : List.of("/api/v1/users/disable", "/api/v1/users/enable", "/api/v1/users/mfa/reset")) {
            mvc.perform(post(route)
                            .session(admin)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"userId\":\"not-a-uuid\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("a user id has to be a UUID"))
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
    }

    /**
     * The promise {@code T205} makes: suspension ends the sessions the account already holds, and the next
     * request carrying one is refused. Before the registry existed this test asserted the opposite, because
     * there was nowhere to evict from.
     */
    @Test
    void suspendingSomebodyEndsTheSessionTheyHold() throws Exception {
        String login = "insession." + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        MockHttpSession person = signInAndRotate(login, NEW_SECRET, "in-session-secret-1");
        String personId = rosterIdOf(login);

        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/tenants").session(person)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"in-session-secret-1\"}"))
                .andExpect(status().isUnauthorized());
    }

    /**
     * Two routes meeting on the same account, and the order that must not work: a suspended person handed a
     * fresh password by an administrator still cannot sign in. If a reset lifted the suspension — or if the
     * login path checked the credential and not the status — "the account is stopped" would mean nothing to
     * anybody with an owner's patience. {@code T8i} writes the credential and nothing else; this is what that
     * decision is worth.
     */
    @Test
    void aHandedOutPasswordIsNoWayBackIntoASuspendedAccount() throws Exception {
        String login = "stopped.shut." + UUID.randomUUID().toString().substring(0, 6);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        signInAndRotate(login, NEW_SECRET, "their-own-one-1");
        String personId = rosterIdOf(login);

        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/v1/users/password/reset")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\",\"password\":\"a-handout-secret\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(post("/api/v1/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"a-handout-secret\"}"))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/v1/users/enable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isNoContent());
        // And when they do come back, they come back owing the rotation the handout created: two routes, and
        // neither one is a way around the other.
        MockHttpSession back = signInExpecting(login, "a-handout-secret", true);
        mvc.perform(get("/api/v1/tenants").session(back)).andExpect(status().isForbidden());
    }

    /**
     * {@code T8c}'s invariant, reached by a different verb: the rows and the roles all stay when a person is
     * suspended, so the last owner who can still sign in is exactly as load-bearing as the only owner there is.
     * Walked as two suspensions rather than one, because one refusal could be an accident about a specific
     * person — what is being protected is the number of people left.
     */
    @Test
    void theSecondToLastOwnerCanBeStoppedButTheLastOneCannot() throws Exception {
        String second = "last.owner.b." + UUID.randomUUID().toString().substring(0, 6);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + second + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OWNER\"]}"))
                .andExpect(status().isCreated());
        MockHttpSession secondSession = signInAndRotate(second, NEW_SECRET, "second-owner-secret");
        String firstId = rosterIdOf(ADMIN);
        String secondId = rosterIdOf(second);

        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + firstId + "\"}"))
                .andExpect(status().isNoContent());

        // The suspension above ended the provisioner's own session, which is the new behaviour. The second
        // owner drives the rest of the walk so the test measures the count, not a session that is gone.
        mvc.perform(post("/api/v1/users/disable")
                        .session(secondSession)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + secondId + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("last active owner")));

        // The 400 rather than a 403 is the whole message: the caller has the permission, and the state that
        // would follow is what is refused. Putting the first one back proves it was the count, not the person.
        mvc.perform(post("/api/v1/users/enable")
                        .session(secondSession)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + firstId + "\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/v1/users/disable")
                        .session(secondSession)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + secondId + "\"}"))
                .andExpect(status().isNoContent());
    }

    @Test
    void aRefusedOrUnprotectedStatusRequestChangesNobody() throws Exception {
        String login = "status.noop." + UUID.randomUUID().toString().substring(0, 6);
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + login + "\",\"password\":\"" + NEW_SECRET
                                + "\",\"roles\":[\"OPERATOR\"]}"))
                .andExpect(status().isCreated());
        String personId = rosterIdOf(login);

        mvc.perform(post("/api/v1/users/enable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("already active")));
        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/users/disable")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + personId + "\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/users/disable")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("holds a role in the tenant you are standing in")));

        assertEquals("ACTIVE", statusInRoster(login), "every request above was refused");
        signInExpecting(login, NEW_SECRET, true);
    }

    @Test
    void anOperatorMayNeitherSuspendNorReinstate() throws Exception {
        String peer = "status.peer." + UUID.randomUUID().toString().substring(0, 6);
        String operator = "status.op." + UUID.randomUUID().toString().substring(0, 6);
        for (String created : List.of(peer, operator)) {
            mvc.perform(post("/api/v1/users")
                            .session(admin)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"loginName\":\"" + created + "\",\"password\":\"" + NEW_SECRET
                                    + "\",\"roles\":[\"OPERATOR\"]}"))
                    .andExpect(status().isCreated());
        }
        // Rotated first, or the 403 below would be the rotation guard rather than the authorization layer.
        MockHttpSession asOperator = signInAndRotate(operator, NEW_SECRET, "operator-status-secret");
        String peerId = rosterIdOf(peer);

        for (String verb : List.of("disable", "enable")) {
            mvc.perform(post("/api/v1/users/" + verb)
                            .session(asOperator)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"userId\":\"" + peerId + "\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error", containsString("MANAGE_USER_STATUS")));
        }
        assertEquals("ACTIVE", statusInRoster(peer));
    }

    private String statusInRoster(String loginName) throws Exception {
        String roster = roster();
        for (Object row : (List<?>) JsonPath.read(roster, "$.records")) {
            // Bound to Object before stringifying: JsonPath.read is generic, and passed straight into
            // String.valueOf it infers char[] and throws a ClassCastException on a String value.
            Object name = JsonPath.read(row, "$.loginName");
            if (loginName.equals(String.valueOf(name))) {
                Object status = JsonPath.read(row, "$.status");
                return String.valueOf(status);
            }
        }
        throw new AssertionError(loginName + " is not in the roster at all: " + roster);
    }

    /**
     * The whole chain, read the way a client that actually needs the answer has to read it: following the
     * cursor until the page says there is no more.
     *
     * <p>This class shares one SQLite file and one chain across every test in it, so a test's own event can sit
     * anywhere in that sequence — and {@code GET /api/v1/audit} answers with the <em>oldest</em> page by
     * default. Reading the default page was already a luck-based assertion (six more tests in this file pushed
     * the chain past the 100-event default and turned one older test red for a reason that had nothing to do
     * with what it was checking); paging makes it a statement about the chain rather than about how many tests
     * happen to have run first.
     */
    private String chain() throws Exception {
        StringBuilder all = new StringBuilder();
        long after = 0;
        for (int page = 0; page < 50; page++) {
            String body = mvc.perform(get("/api/v1/audit")
                            .session(admin)
                            .param("afterSeq", Long.toString(after))
                            .param("limit", "500"))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            all.append(body);
            List<?> entries = (List<?>) JsonPath.read(body, "$.entries");
            if (entries.isEmpty()) {
                return all.toString();
            }
            Object lastSeq = JsonPath.read(entries.get(entries.size() - 1), "$.seq");
            after = Long.parseLong(String.valueOf(lastSeq));
            // Bound to Object before stringifying, for the third time in this file: JsonPath.read is generic,
            // and a Boolean passed straight into String.valueOf infers char[] and throws. The trap keeps
            // reappearing at each new call site, which is the argument for writing it down once more.
            Object more = JsonPath.read(body, "$.possiblyMore");
            if (!Boolean.parseBoolean(String.valueOf(more))) {
                return all.toString();
            }
        }
        throw new AssertionError("the chain did not finish page-reading in 50 pages; last seq " + after);
    }

    private String rosterIdOf(String loginName) throws Exception {
        String roster = roster();
        for (Object row : (List<?>) JsonPath.read(roster, "$.records")) {
            // Bound to Object before stringifying: JsonPath.read is generic, and passed straight into
            // String.valueOf it infers char[] and throws a ClassCastException on a String value.
            Object name = JsonPath.read(row, "$.loginName");
            if (loginName.equals(String.valueOf(name))) {
                Object id = JsonPath.read(row, "$.id");
                return String.valueOf(id);
            }
        }
        throw new AssertionError(loginName + " is not in the roster at all: " + roster);
    }

    private boolean exists(String loginName) {
        return users.findByLogin(loginName).isPresent();
    }

    private String roster() throws Exception {
        // The backend's default page is 10 (the console's own page size), and these cases look up one
        // account among a roster that has grown past that. Ask for the ceiling rather than the first page.
        return mvc.perform(get("/api/v1/tenants/members?current=1&size=200").session(admin))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
    }

    private static boolean passwordChangeRequiredOf(String roster, String loginName) {
        for (Object row : (List<?>) JsonPath.read(roster, "$.records")) {
            // Bound to Object before stringifying: JsonPath.read is generic, and passed straight into
            // String.valueOf it infers char[] and throws a ClassCastException on a String value.
            Object name = JsonPath.read(row, "$.loginName");
            if (loginName.equals(String.valueOf(name))) {
                Object flag = JsonPath.read(row, "$.passwordChangeRequired");
                return Boolean.parseBoolean(String.valueOf(flag));
            }
        }
        throw new AssertionError(loginName + " is not in the roster at all: " + roster);
    }

    private static int occurrences(String haystack, String needle) {
        int count = 0;
        for (int at = haystack.indexOf(needle); at >= 0; at = haystack.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    /**
     * The flow every test that needs a *working* account now has to walk: sign in with the secret the
     * administrator chose, replace it, and only then use the account. Skipping the middle step used to be
     * possible; a session that has not rotated yet is refused by design, so a test that wants an OPERATOR's
     * 403 from the authorization layer has to get past this guard first — otherwise it passes for the wrong
     * reason, which is worse than failing.
     */
    private MockHttpSession signInAndRotate(String loginName, String issued, String chosen) throws Exception {
        MockHttpSession session = signInExpecting(loginName, issued, true);
        mvc.perform(post("/api/v1/session/password")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + issued + "\",\"newPassword\":\"" + chosen + "\"}"))
                .andExpect(status().isNoContent());
        return session;
    }

    private MockHttpSession signIn(String loginName, String password) throws Exception {
        return signInExpecting(loginName, password, null);
    }

    /**
     * The login response is where an operator is told what still has to be done, so a test that cares can read
     * it there instead of discovering the requirement by being refused later.
     */
    private MockHttpSession signInExpecting(String loginName, String password, Boolean expectedChangeRequired)
            throws Exception {
        MockHttpSession session = new MockHttpSession();
        var answered = mvc.perform(post("/api/v1/login")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"" + loginName + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk());
        if (expectedChangeRequired != null) {
            answered.andExpect(jsonPath("$.passwordChangeRequired").value(expectedChangeRequired));
        }
        return session;
    }
}
