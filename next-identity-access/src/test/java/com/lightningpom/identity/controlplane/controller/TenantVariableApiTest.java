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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.DeleteTenantVariableUseCase;
import com.lightningpom.core.usecase.ListTenantVariablesUseCase;
import com.lightningpom.core.usecase.SetTenantVariableUseCase;
import com.lightningpom.core.variable.TenantVariable;
import com.lightningpom.core.variable.TenantVariableCipher;
import com.lightningpom.core.variable.TenantVariableStore;
import com.lightningpom.identity.client.TenantVariableClient;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Tenant variables over HTTP: OWNER writes, the list never carries a value, and a bad name is a 400
 * rather than a constraint violation surfacing as a 500.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=variable_admin",
            "lightningpom.security.bootstrap-admin-password=variable-secret-long"
        })
class TenantVariableApiTest {

    private static final String DATABASE = "target/tenant-variable-api-test-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "variable_admin";
    private static final java.util.UUID ADMIN_ID = java.util.UUID.randomUUID();
    private static final java.util.UUID VIEWER_ID = java.util.UUID.randomUUID();
    private static final String ADMIN_SECRET = "variable-secret-long";
    private static final String OPERATOR = "variable_operator";
    private static final String OPERATOR_SECRET = "operator-secret-long";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private TenantStore tenants;

    @Autowired
    private UserStore users;

    @Autowired
    private PasswordHasher hasher;

    /**
     * The rows belong to system-config after the split; this suite is the console's facade, so it crosses
     * the same {@link TenantVariableClient} port with the owning service's real use cases behind an in-memory
     * store instead of an HTTP hop to a second process. The use cases still enforce the role rule, the name
     * rule and the sealing, which is the behaviour these routes promise.
     */
    @TestConfiguration
    static class LocalVariables {

        @Bean
        TenantVariableStore testTenantVariableStore() {
            return new InMemoryStore();
        }

        @Bean
        @Primary
        TenantVariableCipher testTenantVariableCipher() {
            return new FixedCipher();
        }

        @Bean
        @Primary
        TenantVariableClient localTenantVariableClient(
                TenantVariableStore store, TenantVariableCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
            ListTenantVariablesUseCase list = new ListTenantVariablesUseCase(store);
            SetTenantVariableUseCase set = new SetTenantVariableUseCase(store, cipher, audit, unitOfWork);
            DeleteTenantVariableUseCase delete = new DeleteTenantVariableUseCase(store, audit, unitOfWork);
            return new TenantVariableClient() {
                @Override
                public PageResult<TenantVariable> page(Principal caller, PageRequest request) {
                    return list.page(caller, request);
                }

                @Override
                public TenantVariable set(Principal caller, String key, String value, boolean secret, Instant now) {
                    return set.set(caller, key, value, secret, now);
                }

                @Override
                public boolean delete(Principal caller, String key, Instant now) {
                    return delete.delete(caller, key, now);
                }
            };
        }
    }

    private static final class InMemoryStore implements TenantVariableStore {

        private final Map<String, TenantVariable> rows = new LinkedHashMap<>();

        @Override
        public PageResult<TenantVariable> page(TenantId tenant, PageRequest request) {
            List<TenantVariable> visible = rows.values().stream()
                    .filter(row -> row.tenant().equals(tenant))
                    .sorted(Comparator.comparing(TenantVariable::key))
                    .toList();
            return PageResult.of(visible, visible.size(), request);
        }

        @Override
        public List<TenantVariable> listAll(TenantId tenant) {
            return rows.values().stream()
                    .filter(row -> row.tenant().equals(tenant))
                    .sorted(Comparator.comparing(TenantVariable::key))
                    .toList();
        }

        @Override
        public Optional<TenantVariable> find(TenantId tenant, String key) {
            return Optional.ofNullable(rows.get(key)).filter(row -> row.tenant().equals(tenant));
        }

        @Override
        public void save(TenantVariable variable) {
            rows.put(variable.key(), variable);
        }

        @Override
        public boolean delete(TenantId tenant, String key) {
            TenantVariable row = rows.get(key);
            if (row == null || !row.tenant().equals(tenant)) {
                return false;
            }
            rows.remove(key);
            return true;
        }
    }

    private static final class FixedCipher implements TenantVariableCipher {

        @Override
        public SealedSecret seal(String plaintext) {
            return new SealedSecret("sealed:" + plaintext, 1);
        }

        @Override
        public String open(SealedSecret sealed) {
            return sealed.ciphertext().substring("sealed:".length());
        }
    }

    @Test
    void anOwnerWritesAndTheListShowsNamesWithoutValues() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(put("/api/v1/tenant-variables/DB_HOST")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"db.internal\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.key").value("DB_HOST"))
                .andExpect(jsonPath("$.secret").value(false));

        mvc.perform(put("/api/v1/tenant-variables/API_TOKEN")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"plain-token\",\"secret\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.secret").value(true));

        MvcResult list = mvc.perform(get("/api/v1/tenant-variables").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].key").value("API_TOKEN"))
                .andExpect(jsonPath("$.records[1].key").value("DB_HOST"))
                .andReturn();
        assertThat(list.getResponse().getContentAsString())
                .doesNotContain("plain-token")
                .doesNotContain("db.internal")
                .as("the list is a name inventory, not a copy of the configuration");
    }

    @Test
    void anOperatorCannotWriteOrReadTheSet() throws Exception {
        MockHttpSession operator = signInOperator();

        mvc.perform(put("/api/v1/tenant-variables/DB_HOST")
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/tenant-variables").session(operator)).andExpect(status().isForbidden());
    }

    @Test
    void aNameOutsideThePlaceholderRuleIsABadRequest() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);

        mvc.perform(put("/api/v1/tenant-variables/not-a-name")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"x\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deletingSaysWhetherThisCallRemovedTheRow() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        mvc.perform(put("/api/v1/tenant-variables/GONE")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"x\"}"))
                .andExpect(status().isOk());

        mvc.perform(delete("/api/v1/tenant-variables/GONE").session(owner).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.removed").value(true));
        mvc.perform(delete("/api/v1/tenant-variables/GONE").session(owner).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.removed").value(false));
    }

    private MockHttpSession signInOperator() throws Exception {
        Instant now = Instant.now();
        if (users.findByLogin(OPERATOR).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(),
                            OPERATOR,
                            "Variable Operator",
                            hasher.hash(OPERATOR_SECRET.toCharArray()),
                            now),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR),
                    now);
        }
        return signIn(OPERATOR, OPERATOR_SECRET);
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
