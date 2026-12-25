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

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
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
 * The configuration CRUD over real HTTP: the create answer carries the row without bookkeeping lies, a
 * second row for one name is the conflict, a lost optimistic race is the conflict that says re-read, and a
 * repository a configuration still names refuses to be forgotten.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=config_admin",
            "lightningpom.security.bootstrap-admin-password=first-operator-secret"
        })
class BuildConfigApiTest {

    private static final String DATABASE = "target/build-config-api-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "pipeline_admin";
    private static final java.util.UUID ADMIN_ID = java.util.UUID.randomUUID();
    private static final java.util.UUID VIEWER_ID = java.util.UUID.randomUUID();
    private static final String ADMIN_SECRET = "first-operator-secret";
    private static final String OPERATOR = "config_operator";
    private static final String OPERATOR_SECRET = "operator-secret-long";
    private static final String VIEWER = "config_viewer";
    private static final String VIEWER_SECRET = "viewer-secret-long";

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

    @Autowired
    private GitRepositoryStore repositories;

    // One repository for the whole class: the seed is idempotent by url, and a fresh id per test would
    // point configurations at a row the previous test already named differently.
    private static final UUID repositoryId = UUID.randomUUID();

    @BeforeEach
    void seedAccountsAndRepository() {
        Instant now = Instant.now();
        if (users.findByLogin(OPERATOR).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(),
                            OPERATOR,
                            "Build Operator",
                            hasher.hash(OPERATOR_SECRET.toCharArray()),
                            now),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR),
                    now);
        }
        if (users.findByLogin(VIEWER).isEmpty()) {
            users.save(
                    UserAccount.local(
                            UUID.randomUUID(), VIEWER, "Build Viewer", hasher.hash(VIEWER_SECRET.toCharArray()), now),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    now);
        }
        // idempotent: the three cases share one database and one repository row
        if (repositories
                .findByUrl(TenantId.STANDALONE, "https://git.example.com/acme/widget.git")
                .isEmpty()) {
            repositories.create(new GitRepository(
                    repositoryId,
                    TenantId.STANDALONE,
                    "https://git.example.com/acme/widget.git",
                    "ops",
                    new SealedSecret("sealed", 1),
                    ADMIN,
                    now));
        }
    }

    @Test
    void aConfigIsCreatedListedEditedAndDeleted() throws Exception {
        MockHttpSession owner = signIn();
        String body = "{\"name\":\"widget-main\",\"repositoryId\":\"" + repositoryId
                + "\",\"branch\":\"main\",\"buildCommand\":\"mvn -B package\","
                + "\"artifactPaths\":[\"target/app.jar\"],\"retentionDays\":14}";

        MvcResult created = mvc.perform(post("/api/v1/build-configs")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("widget-main"))
                .andExpect(jsonPath("$.branch").value("main"))
                .andExpect(jsonPath("$.retentionDays").value(14))
                .andReturn();

        String id = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
        long stamp = Long.parseLong(JsonPath.read(created.getResponse().getContentAsString(), "$.updatedAtEpochMillis")
                .toString());

        mvc.perform(post("/api/v1/build-configs")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAME_TAKEN"));

        mvc.perform(put("/api/v1/build-configs/{id}", id)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body.replace("\"branch\":\"main\"", "\"branch\":\"release/1.x\"")
                                .replace("}", ",\"updatedAtEpochMillis\":" + stamp + "}")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.branch").value("release/1.x"));

        // The same snapshot again: the first update consumed it, so this one is the lost race.
        mvc.perform(put("/api/v1/build-configs/{id}", id)
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body.replace("\"branch\":\"main\"", "\"branch\":\"main2\"")
                                .replace("}", ",\"updatedAtEpochMillis\":" + stamp + "}")))
                .andExpect(status().isConflict());

        mvc.perform(delete("/api/v1/build-configs/{id}", id).session(owner).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/build-configs").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records").isEmpty());
    }

    @Test
    void aRepositoryAConfigStillNamesRefusesToBeForgotten() throws Exception {
        MockHttpSession owner = signIn();
        String body = "{\"name\":\"pinned\",\"repositoryId\":\"" + repositoryId
                + "\",\"branch\":\"main\",\"buildCommand\":\"mvn -B package\","
                + "\"artifactPaths\":[\"target/app.jar\"],\"retentionDays\":14}";
        mvc.perform(post("/api/v1/build-configs")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());

        // The repository row is deleted over the pipeline service's internal door: the console route moved to
        // identity-access with the split, while the owning use case and its in-use refusal stayed here.
        mvc.perform(post("/internal/git-repository-client/delete-git-repository")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"callerId\":\"" + UUID.randomUUID() + "\",\"tenantId\":\"" + TenantId.STANDALONE
                                + "\",\"repositoryId\":\"" + repositoryId + "\",\"now\":\"" + Instant.now() + "\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void anOperatorListsAndWritesButAnObserverSeesNothing() throws Exception {
        MockHttpSession owner = signIn();
        MockHttpSession operator = signIn(OPERATOR, OPERATOR_SECRET);
        MockHttpSession viewer = signIn(VIEWER, VIEWER_SECRET);

        String body = "{\"name\":\"operator-owned\",\"repositoryId\":\"" + repositoryId
                + "\",\"branch\":\"main\",\"buildCommand\":\"mvn -B package\","
                + "\"artifactPaths\":[\"target/app.jar\"],\"retentionDays\":14}";
        mvc.perform(post("/api/v1/build-configs")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());

        mvc.perform(get("/api/v1/build-configs").session(operator)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/build-configs").session(viewer)).andExpect(status().isForbidden());

        mvc.perform(post("/api/v1/build-configs")
                        .session(operator)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body.replace("operator-owned", "operator-second")))
                .andExpect(status().isCreated());

        String id = JsonPath.read(
                mvc.perform(get("/api/v1/build-configs").session(operator))
                        .andReturn()
                        .getResponse()
                        .getContentAsString(),
                "$.records[0].id");
        mvc.perform(delete("/api/v1/build-configs/{id}", id).session(viewer).with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    void aMalformedArtifactPathIsRefusedBeforeAnythingIsWritten() throws Exception {
        MockHttpSession owner = signIn();
        mvc.perform(post("/api/v1/build-configs")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"traversal\",\"repositoryId\":\"" + repositoryId
                                + "\",\"branch\":\"main\",\"buildCommand\":\"mvn\",\"artifactPaths\":[\"../etc\"],"
                                + "\"retentionDays\":14}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/build-configs")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"forever\",\"repositoryId\":\"" + repositoryId
                                + "\",\"branch\":\"main\",\"buildCommand\":\"mvn\",\"artifactPaths\":[\"a\"],"
                                + "\"retentionDays\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/build-configs").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.name == 'traversal')]").isEmpty());
    }

    private MockHttpSession signIn() throws Exception {
        return signIn(ADMIN, ADMIN_SECRET);
    }

    private MockHttpSession signIn(String loginName, String password) {
        return PipelineBoundaryAuth.sessionFor(loginName);
    }
}
