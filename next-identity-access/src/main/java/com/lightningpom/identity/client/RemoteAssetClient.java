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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.docker.DockerRegistryTakenException;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/**
 * The asset-operations service, reached over its internal door.
 *
 * <p>The base URL is a property, because the two services are deployed separately and the address is a
 * deployment fact rather than a constant in the code. The caller's identity travels as headers: the
 * owning service is the one that authorizes the write, so it has to know who is asking and under which
 * roles.
 */
public final class RemoteAssetClient implements AssetClient {

    /** The tenant the call stands in. */
    public static final String TENANT_HEADER = "X-LightningPom-Tenant";

    /** The account the call stands for. */
    public static final String USER_HEADER = "X-LightningPom-User";

    /** The roles that account holds, comma separated. */
    public static final String ROLES_HEADER = "X-LightningPom-Roles";

    private static final String BASE = "/internal/asset-client";

    private final RestClient http;
    private final String baseUrl;

    public RemoteAssetClient(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public ScriptRecord createScript(
            Principal caller,
            String name,
            String description,
            String body,
            ScriptKind kind,
            String defaultArgs,
            Instant now) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("name", name);
        request.put("description", description);
        request.put("body", body);
        request.put("kind", kind);
        request.put("defaultArgs", defaultArgs);
        request.put("nowEpochMillis", now.toEpochMilli());
        return post("/create-script", caller, request, ScriptRecord.class);
    }

    @Override
    public PageResult<ScriptRecord> pageScripts(Principal caller, String query, PageRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("current", request.current());
        body.put("size", request.size());
        return post("/page-scripts", caller, body, new ParameterizedTypeReference<PageResult<ScriptRecord>>() {});
    }

    @Override
    public ScriptRecord findScript(Principal caller, UUID id) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("tenantId", caller.tenant().value().toString());
        request.put("id", id.toString());
        return post("/find-script", caller, request, ScriptRecord.class);
    }

    @Override
    public ScriptRecord updateScript(
            Principal caller,
            UUID id,
            String name,
            String description,
            String body,
            ScriptKind kind,
            String defaultArgs,
            Instant expectedUpdatedAt,
            Instant now) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("id", id.toString());
        request.put("name", name);
        request.put("description", description);
        request.put("body", body);
        request.put("kind", kind);
        request.put("defaultArgs", defaultArgs);
        request.put("expectedUpdatedAtEpochMillis", expectedUpdatedAt.toEpochMilli());
        request.put("nowEpochMillis", now.toEpochMilli());
        return post("/update-script", caller, request, ScriptRecord.class);
    }

    @Override
    public boolean deleteScript(Principal caller, UUID id, Instant now) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("id", id.toString());
        request.put("nowEpochMillis", now.toEpochMilli());
        Revoked answer = post("/delete-script", caller, request, Revoked.class);
        return answer != null && answer.deleted();
    }

    @Override
    public UUID startScript(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Instant now) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("scriptId", scriptId.toString());
        request.put("agentId", agentId.value().toString());
        request.put("variables", variables);
        request.put("secretRefs", secretRefs);
        request.put("timeoutMillis", timeoutMillis);
        request.put("nowEpochMillis", now.toEpochMilli());
        Accepted answer = post("/start-script", caller, request, Accepted.class);
        return answer == null ? null : answer.runId();
    }

    @Override
    public PageResult<ScriptRun> pageScriptRuns(Principal caller, UUID scriptId, PageRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scriptId", scriptId.toString());
        body.put("current", request.current());
        body.put("size", request.size());
        return post("/page-script-runs", caller, body, new ParameterizedTypeReference<PageResult<ScriptRun>>() {});
    }

    @Override
    public CommandRunView viewScriptRun(Principal caller, UUID scriptId, UUID runId, long after, int limit) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("scriptId", scriptId.toString());
        request.put("runId", runId.toString());
        request.put("after", after);
        request.put("limit", limit);
        return post("/view-script-run", caller, request, CommandRunView.class);
    }

    @Override
    public CreatedTrigger createScriptTrigger(
            Principal caller,
            UUID scriptId,
            String name,
            AgentId agentId,
            Map<String, String> variables,
            Integer minIntervalSeconds,
            Instant expiresAt,
            Instant now) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("scriptId", scriptId.toString());
        request.put("name", name);
        request.put("agentId", agentId.value().toString());
        request.put("variables", variables);
        request.put("minIntervalSeconds", minIntervalSeconds);
        request.put("expiresAtEpochMillis", expiresAt == null ? null : expiresAt.toEpochMilli());
        request.put("nowEpochMillis", now.toEpochMilli());
        return post("/create-script-trigger", caller, request, CreatedTrigger.class);
    }

    @Override
    public PageResult<ScriptTrigger> pageScriptTriggers(Principal caller, UUID scriptId, PageRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scriptId", scriptId.toString());
        body.put("current", request.current());
        body.put("size", request.size());
        return post(
                "/page-script-triggers", caller, body, new ParameterizedTypeReference<PageResult<ScriptTrigger>>() {});
    }

    @Override
    public RevokedTrigger revokeScriptTrigger(Principal caller, UUID scriptId, UUID triggerId, Instant now) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("scriptId", scriptId.toString());
        request.put("triggerId", triggerId.toString());
        request.put("nowEpochMillis", now.toEpochMilli());
        return post("/revoke-script-trigger", caller, request, RevokedTrigger.class);
    }

    @Override
    public DockerRegistry createDockerRegistry(
            Principal caller, TenantId tenant, String host, String username, String secret, Instant now) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("host", host);
        request.put("username", username);
        request.put("secret", secret);
        request.put("nowEpochMillis", now.toEpochMilli());
        try {
            return post("/create-docker-registry", caller, request, DockerRegistry.class);
        } catch (HttpClientErrorException.Conflict taken) {
            // The owning service already answered 409 NAME_TAKEN; pass the refusal through as its domain
            // exception rather than letting Spring's transport exception turn a caller's conflict into a 500.
            throw new DockerRegistryTakenException(taken.getMessage());
        }
    }

    @Override
    public PageResult<DockerRegistry> pageDockerRegistries(Principal caller, PageRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("current", request.current());
        body.put("size", request.size());
        return post(
                "/page-docker-registries",
                caller,
                body,
                new ParameterizedTypeReference<PageResult<DockerRegistry>>() {});
    }

    @Override
    public void deleteDockerRegistry(Principal caller, UUID id, Instant now) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", id.toString());
        body.put("nowEpochMillis", now.toEpochMilli());
        http.post()
                .uri(BASE + "/delete-docker-registry")
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> identify(headers, caller))
                .body(body)
                .retrieve()
                .toBodilessEntity();
    }

    private <T> T post(String path, Principal caller, Object body, Class<T> type) {
        return http.post()
                .uri(BASE + path)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> identify(headers, caller))
                .body(body)
                .retrieve()
                .body(type);
    }

    private <T> T post(String path, Principal caller, Object body, ParameterizedTypeReference<T> type) {
        return http.post()
                .uri(BASE + path)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> identify(headers, caller))
                .body(body)
                .retrieve()
                .body(type);
    }

    /**
     * The internal door's headers: the caller's tenant, account and roles. The owning service binds the
     * roles it is given; a request without them would be a refusal, not an anonymous read.
     */
    private static void identify(org.springframework.http.HttpHeaders headers, Principal caller) {
        headers.set(TENANT_HEADER, caller.tenant().value().toString());
        headers.set(USER_HEADER, caller.id());
        headers.set(
                ROLES_HEADER,
                caller.roles().stream().map(Enum::name).sorted().collect(java.util.stream.Collectors.joining(",")));
    }

    /** The delete answer: whether there was a row to remove. */
    public record Revoked(boolean deleted) {}

    /** The 202 answer: the id every later poll is addressed by. */
    public record Accepted(UUID runId) {}

    @Override
    public String toString() {
        return "RemoteAssetClient[" + baseUrl + "]";
    }
}
