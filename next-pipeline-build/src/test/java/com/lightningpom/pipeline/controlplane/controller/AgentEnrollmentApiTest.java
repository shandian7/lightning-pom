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

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.RegisterAgentUseCase;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.enroll.EnrollmentCode;
import com.lightningpom.session.SessionPaths;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Assertions;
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
 * The HTTP face of the one request a machine can make before it is anybody.
 *
 * <p>Two properties are worth pinning here rather than at the use case, because they belong to this layer. The
 * first is that this route works with <em>no session and no CSRF token</em>: an endpoint that quietly required
 * either would be unusable by the exact client that has nothing, and the failure would show up as a machine
 * that cannot join. The second is that a refusal never explains itself: "never minted", "already spent" and
 * "expired" answer identically, because the difference between them is a thing an attacker probing codes wants
 * to know and nothing an honest agent needs.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=enroll_admin",
            "lightningpom.security.bootstrap-admin-password=enroll-operator-secret"
        })
class AgentEnrollmentApiTest {

    /** Unique per run: the agent name and the public key are unique constraints, and a leftover database answers 409. */
    private static final String DATABASE = "target/agent-enrollment-api-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    /**
     * Distinct per call — {@code agent.public_key} is unique, which is the whole point of identity here, so the
     * tests must not trip over each other. Hex of a real length: a short one would be refused as malformed.
     */
    private static String key() {
        return "302a300506032b6570032100" + UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * A hex key of exactly {@code chars} characters, and unique every time, so the only thing the calls below
     * claim about it is its length. {@code agent.public_key} is a unique constraint, so a fixed key of the
     * right length would answer 409 on its second use and be mistaken for a verdict about the width.
     */
    private static String keyOfLength(int chars) {
        StringBuilder hex = new StringBuilder(UUID.randomUUID().toString().replace("-", ""));
        while (hex.length() < chars) {
            hex.append("cd");
        }
        return hex.substring(0, chars);
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private EnrollmentCodeStore codes;

    @Autowired
    private AgentStore agents;

    @Autowired
    private AuditRecorder audit;

    @Test
    void aCodeIsRedeemedOverPlainHttpWithNoSessionAndNoCsrfToken() throws Exception {
        String secret = mint("web-enroll-01", 600);

        MvcResult enrolled = mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + secret + "\",\"publicKey\":\"" + key()
                                + "\",\"agentVersion\":\"1.0.0\"}"))
                .andExpect(status().isCreated())
                .andReturn();

        String agentId = JsonPath.read(enrolled.getResponse().getContentAsString(), "$.agentId");
        assertThat(agentId).isNotBlank();
        assertThat(codes.find(EnrollmentCode.digestOf(secret)).orElseThrow().isRedeemed())
                .isTrue();
        assertThat(agents.list(TenantId.STANDALONE).stream().map(row -> row.id().toString()))
                .contains(agentId);
        // the event lands in the tenant the code named, not in whichever tenant the operator was looking at
        assertThat(chain(TenantId.STANDALONE))
                .extracting(entry -> entry.event().action())
                .contains(RegisterAgentUseCase.ACTION);
    }

    /**
     * The three refusals must be indistinguishable from outside: an unknown code, one that has been spent and
     * one that timed out all say the same thing, so nobody can use this endpoint to learn which codes exist.
     */
    @Test
    void everyRefusalSaysTheSameThing() throws Exception {
        String spent = mint("web-enroll-02", 600);
        redeem(spent);

        // a code nobody ever minted: its digest is real, its secret is simply not in the table
        String neverMinted = EnrollmentCode.issue(TenantId.STANDALONE, Duration.ofSeconds(60), Instant.now())
                .secret();
        String expired = mint("web-enroll-03", 1);
        // A one-second TTL is a real expiry, so wait for the record to cross it rather than sleeping a
        // number chosen to be longer than the TTL. The refusal below is what has to be identical.
        String expiredDigest = EnrollmentCode.digestOf(expired);
        await().atMost(Duration.ofSeconds(10))
                .until(() -> Instant.now()
                        .isAfter(codes.find(expiredDigest).orElseThrow().expiresAt()));

        String secondUse = refuse(spent);
        String unknown = refuse(neverMinted);
        String timedOut = refuse(expired);

        assertThat(secondUse).isEqualTo(unknown).isEqualTo(timedOut);
        assertThat(secondUse).contains("not accepted");
        assertThat(secondUse).doesNotContain("expired", "spent", "unknown");
    }

    /**
     * A request that is malformed on its way in must not consume the code inside it: the one-time property means
     * a typo costs the operator a fresh code from the tenant, so the validation that can be done before touching
     * the store has to happen there.
     */
    @Test
    void aMalformedRequestDoesNotSpendTheCodeItCarries() throws Exception {
        String secret = mint("web-enroll-04", 600);

        mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + secret + "\",\"publicKey\":\"zzzz\",\"agentVersion\":\"1.0.0\"}"))
                .andExpect(status().isBadRequest());
        assertThat(codes.find(EnrollmentCode.digestOf(secret)).orElseThrow().isRedeemed())
                .isFalse();

        mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + secret + "\",\"publicKey\":\"" + key() + "\",\"agentVersion\":\"\"}"))
                .andExpect(status().isBadRequest());
        assertThat(codes.find(EnrollmentCode.digestOf(secret)).orElseThrow().isRedeemed())
                .isFalse();

        // and a machine that describes itself at length: agent.agent_version is VARCHAR(32), and before this
        // bound the roster insert refused it on MySQL, so the joining agent met a 500 instead of an instruction
        MvcResult longVersion = mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + secret + "\",\"publicKey\":\"" + key() + "\",\"agentVersion\":\""
                                + "v".repeat(40) + "\"}"))
                .andReturn();
        assertEquals(
                400,
                longVersion.getResponse().getStatus(),
                "a 33-character version has to be answered at the door, not by the roster insert refusing the"
                        + " row on MySQL - before the bound was applied, this request became a 500");
        assertThat(longVersion.getResponse().getContentAsString()).contains("agentVersion must be at most 32");
        assertThat(codes.find(EnrollmentCode.digestOf(secret)).orElseThrow().isRedeemed())
                .isFalse();

        // Hex width alone is not enough: only a 44-byte Ed25519 SPKI is accepted. Neither a wide nor an
        // over-wide blob may reach the roster insert or consume its code.
        String widest = mint("web-enroll-wide-key", 600);
        mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + widest + "\",\"publicKey\":\"" + keyOfLength(256)
                                + "\",\"agentVersion\":\"1.0.0\"}"))
                .andExpect(status().isBadRequest());
        assertThat(codes.find(EnrollmentCode.digestOf(widest)).orElseThrow().isRedeemed())
                .isFalse();

        String overspilled = mint("web-enroll-wider-key", 600);
        MvcResult tooWide = mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + overspilled + "\",\"publicKey\":\"" + keyOfLength(258)
                                + "\",\"agentVersion\":\"1.0.0\"}"))
                .andReturn();
        assertEquals(
                400,
                tooWide.getResponse().getStatus(),
                "258 hex characters cannot fit the column, so the door has to say so rather than the insert");
        assertThat(codes.find(EnrollmentCode.digestOf(overspilled))
                        .orElseThrow()
                        .isRedeemed())
                .isFalse();

        mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + secret + "\",\"publicKey\":\"" + key()
                                + "\",\"agentVersion\":\"1.0.0\"}"))
                .andExpect(status().isCreated());
    }

    /**
     * A refusal that names nothing is a refusal the caller cannot act on, and this route is the one place a
     * machine calls before it has any identity, so whoever built the body has to be told what was wrong with
     * it. Earlier cases settled that for query and multipart parameters; the same complaint
     * reached the JSON body by a different road - the converter swallowed the record's own sentence behind a
     * flat "request body could not be read".
     *
     * <p>What may be surfaced is a sentence this codebase wrote, and nothing else: Jackson's own text names
     * the class it was deserializing, which on a pre-authentication route is a gift to anybody probing the
     * build. The assertions below therefore check both halves - the field is named, and neither an internal
     * type name nor the caller's own text comes back.
     */
    @Test
    void aRefusedBodySaysWhichFieldWithoutSayingAnythingElse() throws Exception {
        String marker = "MARKER-must-not-come-back";
        MvcResult badKey = mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + marker + "\",\"publicKey\":\"zzzz\",\"agentVersion\":\"1.0.0\"}"))
                .andReturn();
        assertThat(badKey.getResponse().getContentAsString()).contains("publicKey");

        MvcResult notJson = mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{oops"))
                .andReturn();
        assertThat(notJson.getResponse().getContentAsString()).contains("not JSON");

        MvcResult wrongShape = mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[1,2]"))
                .andReturn();
        assertThat(wrongShape.getResponse().getContentAsString()).contains("JSON object");

        for (MvcResult answer : List.of(badKey, notJson, wrongShape)) {
            String body = answer.getResponse().getContentAsString();
            Assertions.assertEquals(400, answer.getResponse().getStatus(), body);
            assertThat(body).doesNotContain(marker, "EnrollRequest", "com.lightningpom", "class ");
        }
    }

    /**
     * Reinstalling a machine is the ordinary case: fresh code, same key pair. The platform's identity <em>is</em>
     * the key, so the second code cannot make a second agent -- and the answer has to be a conflict that says so,
     * not the database's own words (this reached the handler as a raw {@code SQLException} the first time the
     * shape was tried, which is a 500 and an operator with no clue what to revoke).
     */
    @Test
    void oneKeyPairCannotBeEnrolledTwiceAndTheSecondCodeSurvivesTheRefusal() throws Exception {
        String shared = key();
        String first = mint("web-dup-01", 600);
        String second = mint("web-dup-02", 600);
        mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + first + "\",\"publicKey\":\"" + shared
                                + "\",\"agentVersion\":\"1.0.0\"}"))
                .andExpect(status().isCreated());

        mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + second + "\",\"publicKey\":\"" + shared.toUpperCase()
                                + "\",\"agentVersion\":\"1.0.0\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(Matchers.containsString("revoke")));

        assertThat(codes.find(EnrollmentCode.digestOf(second)).orElseThrow().isRedeemed())
                .isFalse();
    }

    @Test
    void aRevokedIdentityCanBeEnrolledAgainWithAFreshCode() throws Exception {
        String shared = key();
        String first = mint("web-reinstall-01", 600);
        String second = mint("web-reinstall-01", 600);

        MvcResult enrolled = mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + first + "\",\"publicKey\":\"" + shared
                                + "\",\"agentVersion\":\"1.0.0\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String oldId = JsonPath.read(enrolled.getResponse().getContentAsString(), "$.agentId");
        agents.markRevoked(TenantId.STANDALONE, com.lightningpom.core.AgentId.parse(oldId), Instant.now());

        MvcResult replacement = mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + second + "\",\"publicKey\":\"" + shared.toUpperCase()
                                + "\",\"agentVersion\":\"1.0.0\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        String newId = JsonPath.read(replacement.getResponse().getContentAsString(), "$.agentId");

        assertThat(newId).isNotEqualTo(oldId);
        assertThat(agents.findById(TenantId.STANDALONE, com.lightningpom.core.AgentId.parse(oldId))
                        .orElseThrow()
                        .isRevoked())
                .isTrue();
        assertThat(agents.findByPublicKey(shared).orElseThrow().id().toString()).isEqualTo(newId);
    }

    /**
     * Everything on this control plane that writes is behind a session and a CSRF token; this is the exception,
     * and the test is the record of it. A missing token here would look like a 403 to the machine and read as a
     * broken deployment.
     */
    @Test
    void theEnrollmentRouteIsReachableWithoutAnyAuthenticationState() throws Exception {
        String secret = mint("web-enroll-05", 600);

        mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + secret + "\",\"publicKey\":\"" + key()
                                + "\",\"agentVersion\":\"1.0.0\"}"))
                .andExpect(status().isCreated());

        // and an operator endpoint still demands what it always did, so the exception did not widen
        mvc.perform(post("/api/v1/enrollment-codes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentName\":\"web-x\",\"ttlSeconds\":60}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/agents")).andExpect(status().isUnauthorized());
    }

    /**
     * A code that was never minted is refused by the use case, not by the CSRF filter: an agent that has nothing
     * must never be answered with a browser's problem, and the refusal keeps the contract's two fields rather than
     * the container's document. The same claim lived in the access-gateway's suite until the route moved here.
     */
    @Test
    void aRejectedCodeKeepsTheUseCaseAnswerRatherThanTheBrowserOnes() throws Exception {
        MvcResult answer = mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"not-a-real-code\",\"publicKey\":\"302a300506032b6570032100"
                                + "ab".repeat(32) + "\",\"agentVersion\":\"test\"}"))
                .andReturn();

        assertEquals(401, answer.getResponse().getStatus());
        String body = answer.getResponse().getContentAsString();
        assertThat(body).doesNotContain("X-CSRF-TOKEN");
        Object code = JsonPath.read(body, "$.code");
        assertThat(code).isEqualTo("ENROLLMENT_CODE_REJECTED");
    }

    /** Mint through the operator surface, so the code under test is one the product itself produced. */
    private String mint(String agentName, long ttlSeconds) throws Exception {
        MockHttpSession session = signIn();
        MvcResult minted = mvc.perform(post("/api/v1/enrollment-codes")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentName\":\"" + agentName + "\",\"ttlSeconds\":" + ttlSeconds + "}"))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(minted.getResponse().getContentAsString(), "$.code");
    }

    private void redeem(String secret) throws Exception {
        mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + secret + "\",\"publicKey\":\"" + key()
                                + "\",\"agentVersion\":\"1.0.0\"}"))
                .andExpect(status().isCreated());
    }

    private MockHttpSession signIn() {
        return PipelineBoundaryAuth.session(java.util.UUID.randomUUID(), TenantId.STANDALONE, Role.OWNER);
    }

    private String refuse(String secret) throws Exception {
        return mvc.perform(post(SessionPaths.AGENT_ENROLLMENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + secret + "\",\"publicKey\":\"" + key()
                                + "\",\"agentVersion\":\"1.0.0\"}"))
                .andExpect(status().isUnauthorized())
                .andReturn()
                .getResponse()
                .getContentAsString();
    }

    private List<AuditChainEntry> chain(TenantId tenant) {
        return audit.chainAfter(tenant, 0, 100);
    }
}
