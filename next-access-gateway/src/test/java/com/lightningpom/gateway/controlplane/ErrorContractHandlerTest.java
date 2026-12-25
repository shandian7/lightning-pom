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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
