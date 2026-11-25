package com.lightningpom.controlplane;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The two answers Spring Security gives before a controller is reached, held to the shape
 * {@code docs/API.md} promises: one field, {@code error}, semantics on the status.
 *
 * <p>This is a behaviour change, which is why the claims ask about the body and not only the status.
 * Both were measured against a running packaged control plane (HANDOFF §10 and §8.1 B): a write without
 * a CSRF token used to arrive as Boot's {@code {"timestamp","status","error","path"}}, and an
 * unauthenticated API call used to arrive with a status and nothing to render. A frontend that shows
 * {@code err.error} - the only field the contract names - would have displayed an empty box on the
 * first request its own sign-in screen makes.
 *
 * <p>Everything the advice already answered must stay exactly as it was, so those paths are asserted
 * here too: the shape must be the same rather than the two writers being trusted to agree.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=contract_admin",
            "lightningpom.security.bootstrap-admin-password=contract-secret-long"
        })
class ErrorContractHandlerTest {

    private static final String DATABASE = "target/error-contract-test-" + UUID.randomUUID() + ".db";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Test
    void anApiCallWithNoSessionSaysTheOneThingTheContractNames() throws Exception {
        MvcResult answer = mvc.perform(get("/api/v1/session")).andReturn();
        assertEquals(
                401,
                answer.getResponse().getStatus(),
                "an unauthenticated API call changed status,"
                        + " which is a different decision than changing its body");

        JsonNode body = fields(answer);
        assertEquals(
                Set.of("code", "error"),
                keys(body),
                "the 401 body is " + body.toString() + " - the contract"
                        + " names exactly these two fields, and Boot's default error document carries four");
        assertEquals(
                "NOT_SIGNED_IN",
                body.get("code").asString(),
                "the anonymous 401 lost the code a client"
                        + " branches on, which is the whole reason the field exists: " + body.toString());
        assertTrue(body.hasNonNull("error"), "a 401 with no sentence is what this slice replaced: " + body.toString());
        assertFalse(
                answer.getResponse().getContentAsString().contains("timestamp"),
                "still Boot's default document: " + answer.getResponse().getContentAsString());
    }

    /**
     * The case the packaged run found. Login is a write, so it needs the token like any other, and this
     * is the single request every operator interface makes first - the message therefore names the
     * endpoint that fixes it instead of just refusing.
     */
    @Test
    void aWriteWithNoTokenNamesTheEndpointThatFixesIt() throws Exception {
        MvcResult answer = mvc.perform(post("/api/v1/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"contract_admin\",\"password\":\"contract-secret-long\"}"))
                .andReturn();
        assertEquals(403, answer.getResponse().getStatus());

        JsonNode body = fields(answer);
        assertEquals(Set.of("code", "error"), keys(body), "the CSRF refusal is " + body.toString());
        assertEquals(
                "CSRF_REQUIRED",
                body.get("code").asString(),
                "the CSRF refusal is no longer told apart from any other 403 by the field meant for that: "
                        + body.toString());
        String message = body.get("error").asString();
        assertTrue(message.contains("csrf"), "the CSRF refusal does not say what to do about it: " + message);
        assertTrue(
                message.contains("/api/v1/csrf"),
                "an operator reading this has to be able to act on it without opening the contract: " + message);
    }

    /**
     * The two writers must produce the same document, not merely two documents that look similar in
     * today's messages: the advice's own wrong-password 401 is compared with the chain's 401 field for
     * field, because that pair is what a client parses with one piece of code.
     */
    @Test
    void theChainAndTheAdviceWriteTheSameDocument() throws Exception {
        JsonNode fromAdvice = fields(mvc.perform(post("/api/v1/login")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"contract_admin\",\"password\":\"wrong-on-purpose\"}"))
                .andReturn());
        JsonNode fromChain = fields(mvc.perform(get("/api/v1/session")).andReturn());

        assertEquals(
                Set.of("code", "error"),
                keys(fromAdvice),
                "the advice's own 401 shape moved: " + fromAdvice.toString());
        assertEquals(
                "CREDENTIALS",
                fromAdvice.get("code").asString(),
                "the advice's 401 no longer names the" + " refusal it is: " + fromAdvice.toString());
        assertEquals(
                keys(fromAdvice),
                keys(fromChain),
                "the chain and the advice no longer write the same"
                        + " document, which is the one thing this slice exists to prevent - advice says "
                        + fromAdvice.toString() + ", chain says " + fromChain.toString());
    }

    /**
     * Openness is not a side effect of the new handler: the shell and its bundle still load with nobody
     * signed in. If the entry point had swallowed the permitted non-{@code /api/} GETs, an operator
     * would be told "not signed in" by a page whose only purpose is to ask them to sign in.
     */
    @Test
    void theShellDoesNotBecomeAProtectedResource() throws Exception {
        MvcResult page = mvc.perform(get("/index.html")).andReturn();
        assertEquals(
                200,
                page.getResponse().getStatus(),
                "the shell now answers the chain: " + page.getResponse().getContentAsString());
        assertTrue(
                page.getResponse().getContentAsString().contains("id=\"lightningpom-shell\""),
                "the page a user needs before they have a session is not the shell any more");

        MvcResult stylesheet = mvc.perform(get("/assets/shell.css")).andReturn();
        assertEquals(
                200,
                stylesheet.getResponse().getStatus(),
                "an asset is not an API call, so it must" + " not have become a 401: "
                        + stylesheet.getResponse().getContentAsString());
    }

    /**
     * The machine's own enrollment POST is CSRF-ignored on purpose - it has no session and its credential
     * is the one-time code. This claim keeps {@code T108}'s matcher and this round's handler from pulling
     * that path into the operator's contract: the rejection is the use case's, with the use case's words.
     */
    @Test
    void theMachinesEnrollmentPathKeepsItsOwnAnswer() throws Exception {
        MvcResult answer = mvc.perform(post("/api/v1/agent/enrollment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"not-a-real-code\",\"publicKey\":\"302a300506032b6570032100"
                                + "ab".repeat(32) + "\",\"agentVersion\":\"test\"}"))
                .andReturn();

        assertFalse(
                answer.getResponse().getContentAsString().contains("X-CSRF-TOKEN"),
                "the machine endpoint was answered by the CSRF handler, so an agent now fails with a"
                        + " browser's problem: " + answer.getResponse().getContentAsString());
        JsonNode body = fields(answer);
        assertEquals(
                Set.of("code", "error"),
                keys(body),
                "the enrollment rejection moved off the advice: " + body.toString());
        assertEquals(
                "ENROLLMENT_CODE_REJECTED",
                body.get("code").asString(),
                "the machine's rejected code" + " lost the field a caller branches on: " + body.toString());
    }

    @Test
    void theNewAnswersAreUtf8JsonEndToEnd() throws Exception {
        MvcResult answer = mvc.perform(get("/api/v1/audit/health")).andReturn();
        String type = String.valueOf(answer.getResponse().getContentType());
        assertTrue(
                type.startsWith("application/json"),
                "the chain wrote " + type + "; a client that parses"
                        + " by content type would not read this as the contract's document");
        assertEquals(
                "UTF-8",
                answer.getResponse().getCharacterEncoding(),
                "the body's charset is the other" + " half of the promise that a message stays readable");
    }

    private static Set<String> keys(JsonNode body) {
        Set<String> names = new TreeSet<>();
        body.propertyNames().forEach(names::add);
        return names;
    }

    private static JsonNode fields(MvcResult answer) throws Exception {
        String body = answer.getResponse().getContentAsString();
        assertTrue(body.startsWith("{"), "the body is not a JSON document at all: " + body);
        return JSON.readTree(body);
    }
}
