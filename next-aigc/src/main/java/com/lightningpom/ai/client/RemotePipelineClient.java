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
package com.lightningpom.ai.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The pipeline-build service, reached over its internal doors for the MCP tools that speak on its behalf.
 *
 * <p>One client covers the three pipeline ports because it is one remote service: the catalog, the runs
 * and the builds all live behind the same base URL and answer to the same caller.
 */
public final class RemotePipelineClient
        implements McpPipelineCatalogClient, McpPipelineRunClient, McpPipelineBuildClient {

    private final RestClient http;
    private final String baseUrl;

    public RemotePipelineClient(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Map<String, Object> listPipelines(Principal caller, TenantId tenant, PageRequest page) {
        Map<String, Object> body = identify(caller, tenant);
        body.put("current", page.current());
        body.put("size", page.size());
        return post("/internal/mcp-pipeline-catalog-client/list-pipelines", body);
    }

    @Override
    public Map<String, Object> viewRun(Principal caller, TenantId tenant, UUID runId) {
        Map<String, Object> body = identify(caller, tenant);
        body.put("runId", runId.toString());
        return post("/internal/mcp-pipeline-run-client/view-run", body);
    }

    @Override
    public Map<String, Object> tailStageLog(
            Principal caller, TenantId tenant, UUID runId, UUID stageRunId, long afterSeq, int limit) {
        Map<String, Object> body = identify(caller, tenant);
        body.put("runId", runId.toString());
        body.put("stageRunId", stageRunId.toString());
        body.put("afterSeq", afterSeq);
        body.put("limit", limit);
        return post("/internal/mcp-pipeline-run-client/tail-stage-log", body);
    }

    @Override
    public Map<String, Object> startRun(
            Principal caller,
            TenantId tenant,
            UUID definitionId,
            Map<String, Object> parameters,
            int priority,
            String idempotencyKey,
            Instant now) {
        Map<String, Object> body = identify(caller, tenant);
        body.put("definitionId", definitionId.toString());
        body.put("parameters", parameters);
        body.put("priority", priority);
        body.put("idempotencyKey", idempotencyKey);
        body.put("now", now == null ? null : now.toString());
        return post("/internal/mcp-pipeline-run-client/start-run", body);
    }

    @Override
    public Map<String, Object> cancelRun(Principal caller, TenantId tenant, UUID runId, Instant now) {
        Map<String, Object> body = identify(caller, tenant);
        body.put("runId", runId.toString());
        body.put("now", now == null ? null : now.toString());
        return post("/internal/mcp-pipeline-run-client/cancel-run", body);
    }

    @Override
    public Map<String, Object> startBuildRun(
            Principal caller, TenantId tenant, UUID configId, String requestedRunnerId, Instant now) {
        Map<String, Object> body = identify(caller, tenant);
        body.put("configId", configId.toString());
        body.put("requestedRunnerId", requestedRunnerId);
        body.put("now", now == null ? null : now.toString());
        return post("/internal/mcp-pipeline-build-client/start-build-run", body);
    }

    @Override
    public Map<String, Object> startBuildRelease(
            Principal caller, TenantId tenant, UUID configId, UUID runId, List<ReleaseTarget> targets, Instant now) {
        Map<String, Object> body = identify(caller, tenant);
        body.put("configId", configId.toString());
        body.put("runId", runId.toString());
        body.put(
                "targets",
                targets.stream()
                        .map(target -> {
                            Map<String, Object> view = new LinkedHashMap<>();
                            view.put("targetAgentId", target.targetAgentId().toString());
                            view.put("rootId", target.rootId());
                            view.put("targetPath", target.targetPath());
                            view.put("replaceExisting", target.replaceExisting());
                            return view;
                        })
                        .toList());
        body.put("now", now == null ? null : now.toString());
        return post("/internal/mcp-pipeline-build-client/start-build-release", body);
    }

    private Map<String, Object> identify(Principal caller, TenantId tenant) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("callerId", caller.id());
        body.put("tenantId", tenant.value().toString());
        return body;
    }

    private Map<String, Object> post(String path, Map<String, Object> request) {
        Map<String, Object> answer = http.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(new ParameterizedTypeReference<Map<String, Object>>() {});
        return answer == null ? Map.of() : answer;
    }

    @Override
    public String toString() {
        return "RemotePipelineClient[" + baseUrl + "]";
    }
}
