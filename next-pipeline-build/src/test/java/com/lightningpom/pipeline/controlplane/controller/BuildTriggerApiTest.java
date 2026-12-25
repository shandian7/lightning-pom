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
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildListener;
import com.lightningpom.core.build.GitCredentials;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.SvnBuildOpen;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SvnInfoResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Bearer-token build triggers over HTTP (P2#17): the three management routes behind a session, and the public
 * door behind a token and nothing else.
 *
 * <p>The public call is sent with no session and no CSRF token on purpose - that is the request a CI job makes.
 * The gateway is a stub because the point of this slice is who may open the door and what the row does between
 * two calls, not how a runner executes a build.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest(
        properties = {
            "lightningpom.security.bootstrap-admin-login=bt_admin",
            "lightningpom.security.bootstrap-admin-password=bt-admin-secret-long"
        })
class BuildTriggerApiTest {

    private static final String DATABASE = "target/build-trigger-api-" + UUID.randomUUID() + ".db";
    private static final String ADMIN = "pipeline_admin";
    private static final java.util.UUID ADMIN_ID = java.util.UUID.randomUUID();
    private static final java.util.UUID VIEWER_ID = java.util.UUID.randomUUID();
    private static final String ADMIN_SECRET = "bt-admin-secret-long";
    private static final String VIEWER = "bt_viewer";
    private static final String VIEWER_SECRET = "bt-viewer-secret-long";
    private static final UUID REPOSITORY = UUID.randomUUID();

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

    @Autowired
    private JdbcTemplate jdbc;

    @TestConfiguration
    static class Gateway {

        /**
         * A trigger that reaches the run use case merges the tenant's variables. This slice has no
         * system-config to ask, so it answers the empty map the port itself defines as "no variables" - the
         * run then behaves exactly as it did before tenant variables existed.
         */
        @Bean
        @Primary
        TenantVariableResolver stubTenantVariables() {
            return TenantVariableResolver.NONE;
        }

        @Bean
        @Primary
        BuildGateway recordingBuildGateway() {
            return new RecordingBuildGateway();
        }

        /**
         * The real cipher reads a versioned envelope this test's hand-written row never carried. The door's
         * question is who may open it, not how a credential is sealed, so the envelope is a plain token.
         */
        @Bean
        @Primary
        GitRepositoryCipher testRepositoryCipher() {
            return new GitRepositoryCipher() {

                @Override
                public SealedSecret seal(GitCredentials credentials) {
                    return new SealedSecret("sealed", 1);
                }

                @Override
                public GitCredentials open(SealedSecret sealed) {
                    return new GitCredentials("ops", "token", null);
                }
            };
        }
    }

    @BeforeEach
    void seedAccountsAndRepository() {
        Instant now = Instant.now();
        PipelineTestRbac.seedBuiltinRoles(jdbc, TenantId.STANDALONE, now);
        if (users.findByLogin(ADMIN).isEmpty()) {
            users.save(
                    UserAccount.local(
                            PipelineBoundaryAuth.idFor(ADMIN),
                            ADMIN,
                            "Pipeline Admin",
                            hasher.hash(ADMIN_SECRET.toCharArray()),
                            now),
                    TenantId.STANDALONE,
                    Set.of(Role.OWNER),
                    now);
        }
        if (users.findByLogin(VIEWER).isEmpty()) {
            users.save(
                    UserAccount.local(
                            PipelineBoundaryAuth.idFor(VIEWER),
                            VIEWER,
                            "Build Viewer",
                            hasher.hash(VIEWER_SECRET.toCharArray()),
                            now),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    now);
        }
        if (repositories
                .findByUrl(TenantId.STANDALONE, "https://git.example.com/acme/trigger.git")
                .isEmpty()) {
            repositories.create(new GitRepository(
                    REPOSITORY,
                    TenantId.STANDALONE,
                    "https://git.example.com/acme/trigger.git",
                    "ops",
                    new SealedSecret("sealed", 1),
                    ADMIN,
                    now));
        }
    }

    @Test
    void anOwnerMintsADoorAndTheTokenIsShownOnce() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String config = createConfig(owner, "mint");

        MvcResult created = mvc.perform(post("/api/v1/build-configs/" + config + "/triggers")
                        .session(owner)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"ci\",\"minIntervalSeconds\":60}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.token").isString())
                .andExpect(jsonPath("$.trigger.tokenPrefix").isString())
                .andExpect(jsonPath("$.trigger.state").value("ACTIVE"))
                .andExpect(jsonPath("$.trigger.minIntervalSeconds").value(60))
                .andExpect(jsonPath("$.trigger.createdBy").isString())
                .andReturn();
        String body = created.getResponse().getContentAsString();
        String token = JsonPath.read(body, "$.token");
        String prefix = JsonPath.read(body, "$.trigger.tokenPrefix");
        assertThat(token).startsWith("bt_").startsWith(prefix);

        MvcResult list = mvc.perform(
                        get("/api/v1/build-configs/" + config + "/triggers").session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].tokenPrefix").value(prefix))
                .andExpect(jsonPath("$[0].state").value("ACTIVE"))
                .andReturn();
        assertThat(list.getResponse().getContentAsString())
                .doesNotContain(token)
                .as("the list carries the prefix, never the value the prefix belongs to");
    }

    @Test
    void thePublicDoorStartsOneRunWithNoSessionAndNoCsrfToken() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String config = createConfig(owner, "run");
        String token = mint(owner, config, "run", 60);

        MvcResult started = mvc.perform(post("/api/v1/build-triggers/run").header("Authorization", "Bearer " + token))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.runId").isString())
                .andReturn();

        MvcResult list = mvc.perform(
                        get("/api/v1/build-configs/" + config + "/triggers").session(owner))
                .andExpect(status().isOk())
                .andReturn();
        Long lastUsed = JsonPath.read(list.getResponse().getContentAsString(), "$[0].lastUsedAtEpochMillis");
        assertThat(lastUsed)
                .as("the claim that spends the interval is what stamps the row")
                .isNotNull();

        String runId = JsonPath.read(started.getResponse().getContentAsString(), "$.runId");
        mvc.perform(get("/api/v1/build-configs/" + config + "/runs/" + runId).session(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(runId));
    }

    @Test
    void anUnknownOrRevokedTokenIsOneRefusalThatNamesNoReason() throws Exception {
        mvc.perform(post("/api/v1/build-triggers/run").header("Authorization", "Bearer bt_not_a_real_token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BUILD_TRIGGER_REJECTED"))
                .andExpect(jsonPath("$.error").value(containsString("not valid")));

        mvc.perform(post("/api/v1/build-triggers/run"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BUILD_TRIGGER_REJECTED"));

        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String config = createConfig(owner, "revoked");
        String token = mint(owner, config, "revoked", 60);
        String triggerId = firstTriggerId(owner, config);

        mvc.perform(delete("/api/v1/build-configs/" + config + "/triggers/" + triggerId)
                        .session(owner)
                        .with(csrf()))
                .andExpect(status().isNoContent());

        mvc.perform(post("/api/v1/build-triggers/run").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BUILD_TRIGGER_REJECTED"));
    }

    @Test
    void theRowsOwnIntervalAnswersWithAThrottle() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String config = createConfig(owner, "throttle");
        String token = mint(owner, config, "throttle", 3600);

        mvc.perform(post("/api/v1/build-triggers/run").header("Authorization", "Bearer " + token))
                .andExpect(status().isAccepted());

        mvc.perform(post("/api/v1/build-triggers/run").header("Authorization", "Bearer " + token))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("BUILD_TRIGGER_THROTTLED"))
                .andExpect(jsonPath("$.error").value(containsString("3600")));
    }

    @Test
    void anObserverCannotMintListOrRevokeTheDoors() throws Exception {
        MockHttpSession owner = signIn(ADMIN, ADMIN_SECRET);
        String config = createConfig(owner, "observer");
        mint(owner, config, "observer", 60);
        String triggerId = firstTriggerId(owner, config);
        MockHttpSession observer = signIn(VIEWER, VIEWER_SECRET);

        mvc.perform(post("/api/v1/build-configs/" + config + "/triggers")
                        .session(observer)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"sneaky\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/build-configs/" + config + "/triggers").session(observer))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/build-configs/" + config + "/triggers/" + triggerId)
                        .session(observer)
                        .with(csrf()))
                .andExpect(status().isForbidden());
    }

    private String mint(MockHttpSession session, String config, String name, int interval) throws Exception {
        MvcResult created = mvc.perform(post("/api/v1/build-configs/" + config + "/triggers")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"minIntervalSeconds\":" + interval + "}"))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(created.getResponse().getContentAsString(), "$.token");
    }

    private String firstTriggerId(MockHttpSession session, String config) throws Exception {
        MvcResult list = mvc.perform(
                        get("/api/v1/build-configs/" + config + "/triggers").session(session))
                .andExpect(status().isOk())
                .andReturn();
        return JsonPath.read(list.getResponse().getContentAsString(), "$[0].id");
    }

    private String createConfig(MockHttpSession session, String suffix) throws Exception {
        String body = "{\"name\":\"trigger-" + suffix + "-" + UUID.randomUUID()
                + "\",\"repositoryId\":\"" + REPOSITORY
                + "\",\"branch\":\"main\",\"buildCommand\":\"mvn -B package\","
                + "\"artifactPaths\":[\"target/app.jar\"],\"retentionDays\":14}";
        MvcResult created = mvc.perform(post("/api/v1/build-configs")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonPath.read(created.getResponse().getContentAsString(), "$.id");
    }

    private MockHttpSession signIn(String loginName, String password) {
        return PipelineBoundaryAuth.sessionFor(loginName);
    }

    /** Answers the runner question and records the open; a build's progress is not what these cases assert. */
    static final class RecordingBuildGateway implements BuildGateway {

        private static final AgentRecord RUNNER = new AgentRecord(
                AgentId.random(),
                TenantId.STANDALONE,
                "runner",
                "runner-key",
                "1.0.0",
                Instant.now(),
                Instant.now(),
                null);

        private final List<BuildOpen> opened = new ArrayList<>();

        @Override
        public AgentRecord chooseRunner(TenantId tenant, String requestedRunnerId, RepositoryKind kind) {
            return RUNNER;
        }

        @Override
        public void open(AgentRecord runner, BuildOpen request, BuildListener listener) {
            opened.add(request);
        }

        @Override
        public void openDocker(AgentRecord runner, DockerBuildOpen request, BuildListener listener) {
            throw new UnsupportedOperationException("these cases start a git build only");
        }

        @Override
        public void openSvn(AgentRecord runner, SvnBuildOpen request, BuildListener listener) {
            throw new UnsupportedOperationException("these cases start a git build only");
        }

        @Override
        public SvnInfoResult readSvnRevision(AgentRecord runner, SvnInfoRequest request) {
            throw new UnsupportedOperationException("these cases never poll svn");
        }

        @Override
        public void cancel(
                AgentId runnerId,
                String requestId,
                String runId,
                String stageRunId,
                int attempt,
                String ackToken,
                boolean ackRequired) {}

        @Override
        public List<BuildLogChunk> chunks(String requestId, long after, int limit) {
            return List.of();
        }
    }
}
