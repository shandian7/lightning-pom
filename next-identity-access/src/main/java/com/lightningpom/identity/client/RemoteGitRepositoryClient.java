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
package com.lightningpom.identity.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The pipeline-build service, reached over the internal door for the build's git repositories.
 */
public final class RemoteGitRepositoryClient implements GitRepositoryClient {

    private final RestClient http;
    private final String baseUrl;

    public RemoteGitRepositoryClient(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public PageResult<GitRepository> pageGitRepositories(Principal caller, TenantId tenant, PageRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("callerId", caller.id());
        body.put("tenantId", tenant.value().toString());
        body.put("current", request.current());
        body.put("size", request.size());
        return http.post()
                .uri("/internal/git-repository-client/list-git-repositories")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(new ParameterizedTypeReference<PageResult<GitRepository>>() {});
    }

    @Override
    public GitRepository createGitRepository(
            Principal caller,
            TenantId tenant,
            String kind,
            String url,
            String username,
            String password,
            String privateKey,
            String svnUrl,
            String svnUsername,
            String svnTrustAnchor,
            String svnDepth,
            Instant now) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("callerId", caller.id());
        body.put("tenantId", tenant.value().toString());
        body.put("kind", kind);
        body.put("url", url);
        body.put("username", username);
        body.put("password", password);
        body.put("privateKey", privateKey);
        body.put("svnUrl", svnUrl);
        body.put("svnUsername", svnUsername);
        body.put("svnTrustAnchor", svnTrustAnchor);
        body.put("svnDepth", svnDepth);
        body.put("now", now.toString());
        return http.post()
                .uri("/internal/git-repository-client/create-git-repository")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(GitRepository.class);
    }

    @Override
    public void deleteGitRepository(Principal caller, TenantId tenant, UUID repositoryId, Instant now) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("callerId", caller.id());
        body.put("tenantId", tenant.value().toString());
        body.put("repositoryId", repositoryId.toString());
        body.put("now", now.toString());
        http.post()
                .uri("/internal/git-repository-client/delete-git-repository")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public String toString() {
        return "RemoteGitRepositoryClient[" + baseUrl + "]";
    }
}
