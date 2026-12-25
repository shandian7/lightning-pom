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
package com.lightningpom.identity.controlplane.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.security.MfaSecretCipher;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.Totp;
import com.lightningpom.identity.controlplane.oidc.OidcFlow;
import com.lightningpom.identity.tck.support.OidcTestProvider;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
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
 * OIDC over HTTP, against a real loopback issuer.
 *
 * <p>The provider is a small HTTP server rather than a mocked client, so the discovery document, the JWKS, the
 * PKCE-carrying token request and the token's signature are all exercised. The control plane itself runs on the
 * usual SQLite test database and the usual Spring context.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=oidc_admin",
            "lightningpom.security.bootstrap-admin-password=oidc-admin-secret"
        })
class OidcApiTest {

    private static final String DATABASE = "target/oidc-api-test-" + UUID.randomUUID() + ".db";
    private static final OidcTestProvider IDP = OidcTestProvider.start();
    private static final String CLIENT = "client-1";
    private static final Instant NOW = Instant.parse("2026-11-12T10:00:00Z");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
        registry.add("lightningpom.oidc.issuer", IDP::issuer);
        registry.add("lightningpom.oidc.client-id", () -> CLIENT);
        registry.add("lightningpom.oidc.client-secret", () -> "secret");
        registry.add("lightningpom.oidc.redirect-uri", () -> IDP.issuer() + "/callback");
        registry.add("lightningpom.oidc.display-name", () -> "Test SSO");
        registry.add("lightningpom.mfa.enforce-required-roles", () -> "false");
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private UserStore users;

    @Autowired
    private AuditRecorder audit;

    @Autowired
    private MfaStore mfa;

    @Autowired
    private MfaSecretCipher cipher;

    @BeforeAll
    static void cleanDatabase() throws IOException {
        Files.deleteIfExists(Path.of(DATABASE));
    }

    @AfterAll
    static void stopProvider() {
        IDP.close();
    }

    @Test
    void theStatusRouteSaysWhetherTheSecondButtonExists() throws Exception {
        mvc.perform(get("/api/v1/oidc/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.displayName").value("Test SSO"));
    }

    @Test
    void authorizeRedirectsWithStateNonceAndPkceAndTheCallbackOpensTheLocalAccount() throws Exception {
        Person alice = person("alice");
        MockHttpSession session = new MockHttpSession();

        MvcResult authorized = mvc.perform(get("/api/v1/oidc/authorize").session(session))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        Map<String, String> query = query(authorized.getResponse().getRedirectedUrl());
        assertThat(query.get("response_type")).isEqualTo("code");
        assertThat(query.get("client_id")).isEqualTo(CLIENT);
        assertThat(query.get("code_challenge_method")).isEqualTo("S256");
        assertThat(query.get("state")).isNotBlank();
        assertThat(query.get("nonce")).isNotBlank();

        IDP.nextToken(IDP.idToken(query.get("nonce"), "subject-alice", alice.login(), alice.login(), true, CLIENT));
        mvc.perform(get("/api/v1/oidc/callback")
                        .session(session)
                        .param("code", "good-code")
                        .param("state", query.get("state")))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/"));

        mvc.perform(get("/api/v1/session").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(alice.id().toString()))
                .andExpect(jsonPath("$.roles[0]").value("OBSERVER"))
                .andExpect(jsonPath("$.mfaVerifyRequired").value(false));

        assertThat(actions()).contains("identity.oidc.bind", "identity.login");
        assertThat(detailsOf("identity.login")).anyMatch(detail -> detail.contains("via=oidc"));
    }

    /**
     * The account-takeover witness. The bootstrap OWNER is exactly the account an attacker would name at the
     * issuer, and a token that carries that name plus a verified address must not bind it. Once the person proves
     * the local account with a password and completes {@code /me/oidc-bind}, the same subject resolves normally -
     * the explicit route is a door, not a dead end.
     */
    @Test
    void aPrivilegedAccountBindsOnlyThroughTheExplicitRoute() throws Exception {
        MockHttpSession refused = new MockHttpSession();
        Flow refusedFlow = start(refused);
        IDP.nextToken(IDP.idToken(refusedFlow.nonce(), "subject-bootstrap", "oidc_admin", "oidc_admin", true, CLIENT));
        mvc.perform(get("/api/v1/oidc/callback")
                        .session(refused)
                        .param("code", "good-code")
                        .param("state", refusedFlow.state()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/?oidc=failed"));
        mvc.perform(get("/api/v1/session").session(refused)).andExpect(status().isUnauthorized());

        MockHttpSession owner = new MockHttpSession();
        MvcResult signedIn = mvc.perform(post("/api/v1/login")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"oidc_admin\",\"password\":\"oidc-admin-secret\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String ownerId = read(signedIn, "$.id");

        MvcResult started = mvc.perform(
                        post("/api/v1/me/oidc-bind").session(owner).with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        Map<String, String> query = query(read(started, "$.redirectUrl"));

        IDP.nextToken(IDP.idToken(query.get("nonce"), "subject-bootstrap", "not-the-local-name", null, false, CLIENT));
        mvc.perform(get("/api/v1/oidc/callback")
                        .session(owner)
                        .param("code", "good-code")
                        .param("state", query.get("state")))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/?oidc=bound"));

        assertThat(actions()).contains("identity.oidc.bind");
        assertThat(detailsOf("identity.oidc.bind")).anyMatch(detail -> detail.contains("via=explicit"));

        MockHttpSession later = new MockHttpSession();
        Flow laterFlow = start(later);
        IDP.nextToken(IDP.idToken(laterFlow.nonce(), "subject-bootstrap", "somebody-else", null, false, CLIENT));
        complete(later, laterFlow.state());
        mvc.perform(get("/api/v1/session").session(later))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(ownerId))
                .andExpect(jsonPath("$.roles[0]").value("OWNER"));
    }

    @Test
    void aSecondSignInResolvesBySubjectEvenWhenTheUsernameChanged() throws Exception {
        Person alice = person("alice-second");
        Person bob = person("bob-second");
        MockHttpSession first = signIn(login(alice, "subject-alice-second"));

        MockHttpSession second = new MockHttpSession();
        Flow state = start(second);
        IDP.nextToken(IDP.idToken(state.nonce(), "subject-alice-second", bob.login(), null, false, CLIENT));
        complete(second, state.state());

        mvc.perform(get("/api/v1/session").session(second))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(alice.id().toString()));

        mvc.perform(get("/api/v1/session").session(first))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(alice.id().toString()));
    }

    @Test
    void aCallbackWithTheWrongStateLeavesTheBrowserSignedOut() throws Exception {
        person("alice-wrong-state");
        MockHttpSession session = new MockHttpSession();
        Flow state = start(session);
        IDP.nextToken(
                IDP.idToken(state.nonce(), "subject-alice-wrong-state", "alice-wrong-state", null, false, CLIENT));

        mvc.perform(get("/api/v1/oidc/callback")
                        .session(session)
                        .param("code", "good-code")
                        .param("state", "not-the-state"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/?oidc=failed"));

        mvc.perform(get("/api/v1/session").session(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void aProvisionedAccountWithASecondFactorMustProveItBeforeWorkRoutesOpen() throws Exception {
        Person carol = person("carol");
        byte[] secret = Totp.newSecret();
        String sealed = cipher.encrypt(carol.id(), secret);
        mfa.savePending(carol.id(), sealed, Optional.empty(), NOW);
        long step = Totp.stepAt(Instant.now());
        mfa.confirm(carol.id(), sealed, step - 1, NOW);
        String code = Totp.code(secret, Totp.stepAt(Instant.now()));

        MockHttpSession session = signIn(login(carol, "subject-carol"));
        mvc.perform(get("/api/v1/session").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaVerifyRequired").value(true))
                .andExpect(jsonPath("$.mfaEnrolled").value(true));

        mvc.perform(get("/api/v1/tenants").session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MFA_VERIFICATION_REQUIRED"));

        mvc.perform(post("/api/v1/session/mfa/verify")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/session").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mfaVerifyRequired").value(false));
        mvc.perform(get("/api/v1/tenants").session(session)).andExpect(status().isOk());
    }

    @Test
    void aWrongCodeIsRejectedAndASpentCodeIsNamedAsReplayed() throws Exception {
        Person dave = person("dave");
        byte[] secret = Totp.newSecret();
        String sealed = cipher.encrypt(dave.id(), secret);
        mfa.savePending(dave.id(), sealed, Optional.empty(), NOW);
        long step = Totp.stepAt(Instant.now());
        mfa.confirm(dave.id(), sealed, step - 1, NOW);

        MockHttpSession first = signIn(login(dave, "subject-dave"));
        mvc.perform(post("/api/v1/session/mfa/verify")
                        .session(first)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"000000\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MFA_INVALID"));

        String code = Totp.code(secret, Totp.stepAt(Instant.now()));
        mvc.perform(post("/api/v1/session/mfa/verify")
                        .session(first)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isNoContent());

        MockHttpSession second = signIn(login(dave, "subject-dave"));
        mvc.perform(post("/api/v1/session/mfa/verify")
                        .session(second)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MFA_REPLAYED"));
    }

    @Test
    void aSessionWithoutAPendingChallengeHasNothingToVerify() throws Exception {
        Person erin = person("erin");
        MockHttpSession session = signIn(login(erin, "subject-erin"));

        mvc.perform(post("/api/v1/session/mfa/verify")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"123456\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MFA_NOT_PENDING"));
    }

    @Test
    void aReplayedCallbackHasNothingLeftToMatchAndIsRefused() throws Exception {
        Person nina = person("nina");
        MockHttpSession session = new MockHttpSession();
        Flow flow = start(session);
        IDP.nextToken(IDP.idToken(flow.nonce(), "subject-nina", nina.login(), nina.login(), true, CLIENT));
        complete(session, flow.state());

        IDP.nextToken(IDP.idToken(flow.nonce(), "subject-nina", nina.login(), nina.login(), true, CLIENT));
        mvc.perform(get("/api/v1/oidc/callback")
                        .session(session)
                        .param("code", "good-code")
                        .param("state", flow.state()))
                .andExpect(redirectedUrl("/?oidc=failed"));
    }

    @Test
    void aCallbackWithNoPendingFlowInThisBrowserIsRefused() throws Exception {
        person("nobody");

        mvc.perform(get("/api/v1/oidc/callback")
                        .session(new MockHttpSession())
                        .param("code", "good-code")
                        .param("state", "some-state"))
                .andExpect(redirectedUrl("/?oidc=failed"));
    }

    /**
     * The ten-minute ceiling is checked before the code is redeemed: a callback that arrives late answers the
     * same fixed failure, and the issuer's token endpoint is never asked to spend the code.
     */
    @Test
    void anExpiredFlowIsRefusedBeforeTheCodeIsRedeemed() throws Exception {
        Person ivan = person("ivan");
        MockHttpSession session = new MockHttpSession();
        OidcFlow.Pending stale = OidcFlow.start(Instant.now().minus(Duration.ofMinutes(11)));
        session.setAttribute(OidcFlow.ATTRIBUTE, stale);
        IDP.nextToken(IDP.idToken(stale.nonce(), "subject-ivan", ivan.login(), ivan.login(), true, CLIENT));
        int tokenCallsBefore = IDP.tokenHits();

        mvc.perform(get("/api/v1/oidc/callback")
                        .session(session)
                        .param("code", "good-code")
                        .param("state", stale.state()))
                .andExpect(redirectedUrl("/?oidc=failed"));

        assertThat(IDP.tokenHits()).isEqualTo(tokenCallsBefore);
        mvc.perform(get("/api/v1/session").session(session)).andExpect(status().isUnauthorized());
    }

    /**
     * The issuer refusing the code is a sign-in failure, not a session: the browser lands on the fixed failure
     * redirect and nothing is authenticated. The test provider answers {@code invalid_grant} for "bad-code".
     */
    @Test
    void aTokenEndpointRefusalLeavesTheBrowserSignedOut() throws Exception {
        Person judy = person("judy");
        MockHttpSession session = new MockHttpSession();
        Flow flow = start(session);
        IDP.nextToken(IDP.idToken(flow.nonce(), "subject-judy", judy.login(), judy.login(), true, CLIENT));

        mvc.perform(get("/api/v1/oidc/callback")
                        .session(session)
                        .param("code", "bad-code")
                        .param("state", flow.state()))
                .andExpect(redirectedUrl("/?oidc=failed"));

        mvc.perform(get("/api/v1/session").session(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void aSuspendedAccountIsRefusedWithoutSayingWhy() throws Exception {
        Person oliver = person("oliver");
        users.suspendUnlessLastActiveOwner(oliver.id(), NOW);

        MockHttpSession session = new MockHttpSession();
        Flow flow = start(session);
        IDP.nextToken(IDP.idToken(flow.nonce(), "subject-oliver", oliver.login(), oliver.login(), true, CLIENT));
        mvc.perform(get("/api/v1/oidc/callback")
                        .session(session)
                        .param("code", "good-code")
                        .param("state", flow.state()))
                .andExpect(redirectedUrl("/?oidc=failed"));

        mvc.perform(get("/api/v1/session").session(session)).andExpect(status().isUnauthorized());
    }

    /**
     * The account already has a subject under this issuer, so a second one that matches the same email is a
     * conflict, not a rebind: the binding is what resolves the person after the first sign-in.
     */
    @Test
    void aSecondSubjectMatchingTheSameAccountIsAConflictRatherThanARebind() throws Exception {
        Person paula = person("paula");
        signIn(login(paula, "subject-paula-first"));

        MockHttpSession second = new MockHttpSession();
        Flow flow = start(second);
        IDP.nextToken(IDP.idToken(flow.nonce(), "subject-paula-second", paula.login(), paula.login(), true, CLIENT));
        mvc.perform(get("/api/v1/oidc/callback")
                        .session(second)
                        .param("code", "good-code")
                        .param("state", flow.state()))
                .andExpect(redirectedUrl("/?oidc=failed"));

        mvc.perform(get("/api/v1/session").session(second)).andExpect(status().isUnauthorized());
    }

    /**
     * The throttle branch at the OIDC code card. Ten wrong codes from one source are the source ceiling; the next
     * attempt is refused before a code is even compared, which is the 429 the screen renders as "try later".
     */
    @Test
    void repeatedWrongCodesAtTheSecondFactorCardAreThrottled() throws Exception {
        Person grace = person("grace");
        byte[] secret = Totp.newSecret();
        String sealed = cipher.encrypt(grace.id(), secret);
        mfa.savePending(grace.id(), sealed, Optional.empty(), NOW);
        mfa.confirm(grace.id(), sealed, Totp.stepAt(Instant.now()) - 1, NOW);

        MockHttpSession session = signIn(login(grace, "subject-grace"));
        for (int attempt = 0; attempt < LoginThrottle.MAX_FAILURES; attempt++) {
            mvc.perform(post("/api/v1/session/mfa/verify")
                            .session(session)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"000000\"}"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("MFA_INVALID"));
        }

        mvc.perform(post("/api/v1/session/mfa/verify")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + Totp.code(secret, Totp.stepAt(Instant.now())) + "\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("MFA_THROTTLED"));
    }

    /**
     * And the counter is cleared by the thing it counts towards: five failures, a correct code, five more - the
     * tenth failure overall does not block, because the success in between reset the history.
     */
    @Test
    void aSuccessfulCodeClearsTheThrottleHistory() throws Exception {
        Person heidi = person("heidi");
        byte[] secret = Totp.newSecret();
        String sealed = cipher.encrypt(heidi.id(), secret);
        mfa.savePending(heidi.id(), sealed, Optional.empty(), NOW);
        mfa.confirm(heidi.id(), sealed, Totp.stepAt(Instant.now()) - 1, NOW);
        String firstCode = Totp.code(secret, Totp.stepAt(Instant.now()));

        MockHttpSession first = signIn(login(heidi, "subject-heidi"));
        for (int attempt = 0; attempt < 5; attempt++) {
            mvc.perform(post("/api/v1/session/mfa/verify")
                            .session(first)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"000000\"}"))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/v1/session/mfa/verify")
                        .session(first)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + firstCode + "\"}"))
                .andExpect(status().isNoContent());

        MockHttpSession second = signIn(login(heidi, "subject-heidi"));
        for (int attempt = 0; attempt < 5; attempt++) {
            mvc.perform(post("/api/v1/session/mfa/verify")
                            .session(second)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"000000\"}"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("MFA_INVALID"));
        }
        mvc.perform(post("/api/v1/session/mfa/verify")
                        .session(second)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + Totp.code(secret, Totp.stepAt(Instant.now()) + 1) + "\"}"))
                .andExpect(status().isNoContent());
    }

    private MockHttpSession signIn(Login login) throws Exception {
        MockHttpSession session = new MockHttpSession();
        Flow flow = start(session);
        IDP.nextToken(IDP.idToken(flow.nonce(), login.subject(), login.login(), login.login(), true, CLIENT));
        complete(session, flow.state());
        return session;
    }

    private Flow start(MockHttpSession session) throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/oidc/authorize").session(session))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        Map<String, String> query = query(result.getResponse().getRedirectedUrl());
        return new Flow(query.get("state"), query.get("nonce"));
    }

    private void complete(MockHttpSession session, String state) throws Exception {
        mvc.perform(get("/api/v1/oidc/callback")
                        .session(session)
                        .param("code", "good-code")
                        .param("state", state))
                .andExpect(status().is3xxRedirection());
    }

    private Person person(String prefix) {
        String login = prefix + "-" + UUID.randomUUID() + "@example.test";
        UUID id = UUID.randomUUID();
        // Observer on purpose: the first sign-in may bind a non-privileged account from a verified email. An
        // OWNER or OPERATOR reaches OIDC only through the explicit bind route, which has its own test below.
        users.save(
                UserAccount.local(id, login, login, "not-used", NOW), TenantId.STANDALONE, Set.of(Role.OBSERVER), NOW);
        return new Person(id, login);
    }

    private static Login login(Person person, String subject) {
        return new Login(person.login(), subject);
    }

    private List<String> actions() {
        return audit.chainAfter(TenantId.STANDALONE, 0, 200).stream()
                .map(entry -> entry.event().action())
                .toList();
    }

    private List<String> detailsOf(String action) {
        return audit.chainAfter(TenantId.STANDALONE, 0, 200).stream()
                .filter(entry -> entry.event().action().equals(action))
                .map(entry -> entry.event().detail())
                .toList();
    }

    private static String read(MvcResult result, String path) throws Exception {
        return JsonPath.read(result.getResponse().getContentAsString(), path);
    }

    private static Map<String, String> query(String url) {
        Map<String, String> out = new LinkedHashMap<>();
        String raw = URI.create(url).getRawQuery();
        for (String pair : raw.split("&")) {
            int split = pair.indexOf('=');
            out.put(
                    URLDecoder.decode(pair.substring(0, split), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(split + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    private record Person(UUID id, String login) {}

    private record Login(String login, String subject) {}

    private record Flow(String state, String nonce) {}
}
