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

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.UserStore;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Shared fixture for the account-door suites created by splitting UserApiTest.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=provisioner",
            "lightningpom.security.bootstrap-admin-password=provisioner-secret-1"
        })
abstract class UserApiSupport {
    protected static final String ADMIN = "provisioner";
    protected static final String ADMIN_SECRET = "provisioner-secret-1";
    protected static final String NEW_SECRET = "second-person-secret";

    protected static void datasource(DynamicPropertyRegistry registry, String database) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + database);
    }

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected UserStore users;

    @Autowired
    protected AuditRecorder auditChain;

    protected MockHttpSession admin;

    @BeforeEach
    void signInTheProvisioner() throws Exception {
        admin = signIn(ADMIN, ADMIN_SECRET);
    }

    protected String statusInRoster(String loginName) throws Exception {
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
     * This service's own audit chain, read through the recorder port rather than the audit read service:
     * the HTTP audit routes moved to audit-service, while identity only needs to assert its own writes.
     */
    protected String chain() {
        StringBuilder all = new StringBuilder();
        long after = 0;
        for (int page = 0; page < 50; page++) {
            List<AuditChainEntry> entries = auditChain.chainAfter(TenantId.STANDALONE, after, 500);
            if (entries.isEmpty()) {
                break;
            }
            for (AuditChainEntry entry : entries) {
                all.append(entry.event()).append('\n');
                after = Math.max(after, entry.seq());
            }
            if (entries.size() < 500) {
                break;
            }
        }
        return all.toString();
    }

    protected String rosterIdOf(String loginName) throws Exception {
        String roster = roster();
        for (Object row : (List<?>) JsonPath.read(roster, "$.records")) {
            Object name = JsonPath.read(row, "$.loginName");
            if (loginName.equals(String.valueOf(name))) {
                Object id = JsonPath.read(row, "$.id");
                return String.valueOf(id);
            }
        }
        throw new AssertionError(loginName + " is not in the roster at all: " + roster);
    }

    protected boolean exists(String loginName) {
        return users.findByLogin(loginName).isPresent();
    }

    protected String roster() throws Exception {
        return mvc.perform(get("/api/v1/tenants/members?current=1&size=200").session(admin))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
    }

    protected static boolean passwordChangeRequiredOf(String roster, String loginName) {
        for (Object row : (List<?>) JsonPath.read(roster, "$.records")) {
            Object name = JsonPath.read(row, "$.loginName");
            if (loginName.equals(String.valueOf(name))) {
                Object flag = JsonPath.read(row, "$.passwordChangeRequired");
                return Boolean.parseBoolean(String.valueOf(flag));
            }
        }
        throw new AssertionError(loginName + " is not in the roster at all: " + roster);
    }

    protected static int occurrences(String haystack, String needle) {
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
    protected MockHttpSession signInAndRotate(String loginName, String issued, String chosen) throws Exception {
        MockHttpSession session = signInExpecting(loginName, issued, true);
        mvc.perform(post("/api/v1/session/password")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"current\":\"" + issued + "\",\"newPassword\":\"" + chosen + "\"}"))
                .andExpect(status().isNoContent());
        return session;
    }

    protected MockHttpSession signIn(String loginName, String password) throws Exception {
        return signInExpecting(loginName, password, null);
    }

    /**
     * The login response is where an operator is told what still has to be done, so a test that cares can read
     * it there instead of discovering the requirement by being refused later.
     */
    protected MockHttpSession signInExpecting(String loginName, String password, Boolean expectedChangeRequired)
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
