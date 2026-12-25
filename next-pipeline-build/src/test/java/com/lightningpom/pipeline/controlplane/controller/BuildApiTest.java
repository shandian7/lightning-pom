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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.core.TenantId;
import java.time.Instant;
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

/**
 * The repository rows over the pipeline service's internal door. The console route {@code /api/v1/git-repositories}
 * moved to identity-access with the split; the rows, their validation and their sealed credential still live
 * here, and {@code /internal/git-repository-client} is the door the facade reaches. The operator/observer role
 * rules are covered by {@code GitRepositoryUseCasesTest}.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest
class BuildApiTest {

    private static final String DATABASE = "target/build-api-test-" + UUID.randomUUID() + ".db";
    private static final String CALLER = UUID.randomUUID().toString();
    private static final String TENANT = TenantId.STANDALONE.value().toString();

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private MockMvc mvc;

    @Test
    void aRepositoryIsCreatedListedAndDeletedAndItsSecretsAreNeverAnswered() throws Exception {
        String body = "{\"callerId\":\"" + CALLER + "\",\"tenantId\":\"" + TENANT + "\","
                + "\"url\":\"https://Git.Example.com/acme/widget.git\",\"username\":\"ops\","
                + "\"password\":\"hunter2\",\"now\":\"" + Instant.now() + "\"}";

        mvc.perform(post("/internal/git-repository-client/create-git-repository")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value("https://git.example.com/acme/widget.git"))
                .andExpect(jsonPath("$.username").value("ops"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.privateKey").doesNotExist());

        MvcResult listed = mvc.perform(post("/internal/git-repository-client/list-git-repositories")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"callerId\":\"" + CALLER + "\",\"tenantId\":\"" + TENANT + "\","
                                + "\"current\":1,\"size\":20}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].url").value("https://git.example.com/acme/widget.git"))
                .andReturn();
        String id = JsonPath.read(listed.getResponse().getContentAsString(), "$.records[0].id");

        mvc.perform(post("/internal/git-repository-client/create-git-repository")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAME_TAKEN"));

        mvc.perform(post("/internal/git-repository-client/create-git-repository")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"callerId\":\"" + CALLER + "\",\"tenantId\":\"" + TENANT + "\","
                                + "\"url\":\"ftp://git.example.com/a\",\"username\":\"ops\",\"password\":\"p\","
                                + "\"now\":\"" + Instant.now() + "\"}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/internal/git-repository-client/delete-git-repository")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"callerId\":\"" + CALLER + "\",\"tenantId\":\"" + TENANT + "\","
                                + "\"repositoryId\":\"" + id + "\",\"now\":\"" + Instant.now() + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/internal/git-repository-client/delete-git-repository")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"callerId\":\"" + CALLER + "\",\"tenantId\":\"" + TENANT + "\","
                                + "\"repositoryId\":\"" + id + "\",\"now\":\"" + Instant.now() + "\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/internal/git-repository-client/list-git-repositories")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"callerId\":\"" + CALLER + "\",\"tenantId\":\"" + TENANT + "\","
                                + "\"current\":1,\"size\":20}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records").isEmpty());
    }

    @Test
    void anSvnRepositoryIsRecordedWithItsOwnFieldsAndNeverAnswersTheSecret() throws Exception {
        String body = "{\"callerId\":\"" + CALLER + "\",\"tenantId\":\"" + TENANT + "\","
                + "\"kind\":\"SVN\",\"svnUrl\":\"https://SVN.Example.com/acme/trunk\","
                + "\"svnUsername\":\"svn-ops\",\"password\":\"hunter2\",\"svnTrustAnchor\":\"anchor\","
                + "\"now\":\"" + Instant.now() + "\"}";

        mvc.perform(post("/internal/git-repository-client/create-git-repository")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("SVN"))
                .andExpect(jsonPath("$.svnUrl").value("https://svn.example.com/acme/trunk"))
                .andExpect(jsonPath("$.svnUsername").value("svn-ops"))
                .andExpect(jsonPath("$.svnTrustAnchor").value("anchor"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.privateKey").doesNotExist());

        mvc.perform(post("/internal/git-repository-client/list-git-repositories")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"callerId\":\"" + CALLER + "\",\"tenantId\":\"" + TENANT + "\","
                                + "\"current\":1,\"size\":20}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[?(@.kind == 'SVN')]").isNotEmpty());

        mvc.perform(post("/internal/git-repository-client/create-git-repository")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict());
        mvc.perform(post("/internal/git-repository-client/create-git-repository")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"callerId\":\"" + CALLER + "\",\"tenantId\":\"" + TENANT + "\","
                                + "\"kind\":\"SVN\",\"svnUrl\":\"ftp://svn.example.com/a\","
                                + "\"svnUsername\":\"svn-ops\",\"password\":\"p\","
                                + "\"now\":\"" + Instant.now() + "\"}"))
                .andExpect(status().isBadRequest());
    }
}
