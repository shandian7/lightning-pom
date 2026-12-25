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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The account door against hostile input and a forged tenant scope.
 *
 * <p>Two ways a request tries to be somewhere it is not: garbage that should never become a row (empty,
 * padded, control characters, an injection-shaped string), and a caller naming somebody else's tenant in
 * the query. The first has to be refused by validation; the second must not answer with another tenant's
 * roster. Both are about the same promise - a value outside one tenant's world cannot leak into or out of
 * it - which is why they sit together rather than as two decorations of unrelated suites.
 */
class CrossTenantFuzzTest extends UserApiSupport {

    private static final String DATABASE =
            "target/cross-tenant-fuzz-" + UUID.randomUUID() + "-" + System.nanoTime() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        datasource(registry, DATABASE);
    }

    /** Every shape below is refused before it can become a row; none of them appears in the roster. */
    @Test
    void garbageLoginNamesAreRefusedAndLeaveNoAccount() throws Exception {
        List<String> hostile = List.of(
                "",
                " ",
                " ".repeat(64),
                "a".repeat(4096),
                "line\nbreak",
                "tab\tname",
                "quote'name",
                "\"double\"",
                "back\\slash",
                "semi;colon",
                "percent%name",
                "<script>alert(1)</script>",
                "../../etc/passwd");

        for (String loginName : hostile) {
            mvc.perform(post("/api/v1/users")
                            .session(admin)
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"loginName\":\""
                                    + escape(loginName)
                                    + "\",\"displayName\":\"fuzz\",\"password\":\""
                                    + "fuzzed-account-secret"
                                    + "\",\"roles\":[\"OBSERVER\"]}"))
                    .andExpect(result -> {
                        int code = result.getResponse().getStatus();
                        org.junit.jupiter.api.Assertions.assertTrue(
                                code >= 400 && code < 500,
                                "loginName " + printable(loginName) + " was answered " + code + ", expected a refusal");
                    });
            org.junit.jupiter.api.Assertions.assertFalse(
                    exists(loginName), "loginName " + printable(loginName) + " reached the account store");
        }
    }

    /**
     * Naming a foreign tenant cannot widen what this session sees.
     *
     * <p>The answer is allowed to be a refusal or the same roster - what it may never be is a different
     * set. Comparing the account ids with and without the forged parameter catches both shapes: a backend
     * that ignores the parameter answers identically, one that trusts it would return somebody else's rows
     * (or a merge). This machine carries a single tenant, so it proves "no widening", not the isolation
     * between two populated tenants; that half needs a fixture with both and stays unclaimed here.
     */
    @Test
    void aForgedTenantScopeCannotWidenWhatThisSessionSees() throws Exception {
        String stranger = UUID.randomUUID().toString();
        String widened = mvc.perform(get("/api/v1/tenants/members")
                        .session(admin)
                        .param("tenantId", stranger)
                        .param("current", "1")
                        .param("size", "200"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertEquals(accountIds(roster()), accountIds(widened));
    }

    private static java.util.Set<String> accountIds(String page) throws Exception {
        java.util.Set<String> ids = new java.util.TreeSet<>();
        for (Object row : (List<?>) com.jayway.jsonpath.JsonPath.read(page, "$.records")) {
            Object id = com.jayway.jsonpath.JsonPath.read(row, "$.id");
            ids.add(String.valueOf(id));
        }
        return ids;
    }

    /** An observer may not mint credentials even when the payload is well formed. */
    @Test
    void anObserverCannotCreateAccountsEvenWithCleanData() throws Exception {
        mvc.perform(post("/api/v1/users")
                        .session(admin)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"fuzz-observer\",\"displayName\":\"Observer\","
                                + "\"password\":\"issued-observer-secret\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isCreated());
        MockHttpSession observer = signInAndRotate("fuzz-observer", "issued-observer-secret", "chosen-observer-secret");
        mvc.perform(post("/api/v1/users")
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"minted-by-observer\",\"displayName\":\"x\","
                                + "\"password\":\"minted-secret-1\",\"roles\":[\"OBSERVER\"]}"))
                .andExpect(status().isForbidden());
        org.junit.jupiter.api.Assertions.assertFalse(exists("minted-by-observer"));
    }

    private static String escape(String value) {
        StringBuilder escaped = new StringBuilder();
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> escaped.append(c);
            }
        }
        return escaped.toString();
    }

    private static String printable(String value) {
        return value.replace("\n", "\\n").replace("\t", "\\t").replace("\r", "\\r");
    }
}
