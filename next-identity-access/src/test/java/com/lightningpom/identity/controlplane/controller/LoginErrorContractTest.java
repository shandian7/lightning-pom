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

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * The sign-in route's own two refusals, held to the one error shape {@code docs/API.md} names.
 *
 * <p>These lived in the access-gateway's error-contract suite until the split moved {@code SessionController}
 * here: they are about the login route, so they travel with it. One is the filter chain's answer to a write with
 * no CSRF token - the first request every operator interface makes - and the other is the advice's wrong-password
 * 401 compared field for field with the chain's anonymous 401, which is the pair a client parses with one piece
 * of code.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=contract_admin",
            "lightningpom.security.bootstrap-admin-password=contract-secret-long"
        })
class LoginErrorContractTest {

    private static final String DATABASE = "target/login-error-contract-" + UUID.randomUUID() + ".db";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    /**
     * Login is a write, so it needs the token like any other, and it is the single request every operator
     * interface makes first - the message therefore names the endpoint that fixes it instead of just refusing.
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
     * The two writers must produce the same document, not merely two documents that look similar in today's
     * messages: the advice's own wrong-password 401 is compared with the chain's 401 field for field, because
     * that pair is what a client parses with one piece of code.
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
                "the advice's 401 no longer names the refusal it is: " + fromAdvice.toString());
        assertEquals(
                keys(fromAdvice),
                keys(fromChain),
                "the chain and the advice no longer write the same"
                        + " document, which is the one thing this slice exists to prevent - advice says "
                        + fromAdvice.toString() + ", chain says " + fromChain.toString());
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
