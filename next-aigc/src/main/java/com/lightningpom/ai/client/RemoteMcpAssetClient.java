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
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The asset-operations service, reached over its internal door for the MCP tools that speak on its behalf.
 *
 * <p>The base URL is a property: the two services are deployed separately and the address is a deployment
 * fact rather than a constant in the code. The caller's identity travels as headers, because the owning
 * service is the one that authorizes the read or the write.
 */
public final class RemoteMcpAssetClient implements McpAssetClient {

    /** The tenant the call stands in. */
    public static final String TENANT_HEADER = "X-LightningPom-Tenant";

    /** The account the call stands for. */
    public static final String USER_HEADER = "X-LightningPom-User";

    /** The roles that account holds, comma separated. */
    public static final String ROLES_HEADER = "X-LightningPom-Roles";

    private static final String BASE = "/internal/mcp-asset-client";

    private final RestClient http;
    private final String baseUrl;

    public RemoteMcpAssetClient(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Map<String, Object> getAsset(Principal caller, UUID assetId) {
        return post("/get-asset", caller, Map.of("assetId", assetId.toString()));
    }

    @Override
    public Map<String, Object> listScripts(Principal caller, String query, PageRequest page) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query);
        body.put("current", page.current());
        body.put("size", page.size());
        return post("/list-scripts", caller, body);
    }

    @Override
    public Map<String, Object> getScript(Principal caller, UUID scriptId) {
        return post("/get-script", caller, Map.of("scriptId", scriptId.toString()));
    }

    @Override
    public Map<String, Object> listServices(Principal caller, TenantId tenant, PageRequest page) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("current", page.current());
        body.put("size", page.size());
        return post("/list-services", caller, body);
    }

    @Override
    public Map<String, Object> readServiceLogs(Principal caller, TenantId tenant, UUID serviceId, int tailLines) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("serviceId", serviceId.toString());
        body.put("tailLines", tailLines);
        return post("/read-service-logs", caller, body);
    }

    @Override
    public void startService(Principal caller, TenantId tenant, UUID serviceId, Instant now) {
        serviceAction(caller, "/start-service", serviceId, null);
    }

    @Override
    public void stopService(Principal caller, TenantId tenant, UUID serviceId, Instant now) {
        serviceAction(caller, "/stop-service", serviceId, null);
    }

    @Override
    public void restartService(Principal caller, TenantId tenant, UUID serviceId, Instant now) {
        serviceAction(caller, "/restart-service", serviceId, null);
    }

    @Override
    public void deleteService(Principal caller, TenantId tenant, UUID serviceId, String confirmName, Instant now) {
        serviceAction(caller, "/delete-service", serviceId, confirmName);
    }

    private void serviceAction(Principal caller, String path, UUID serviceId, String confirmName) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("serviceId", serviceId.toString());
        if (confirmName != null) {
            body.put("confirmName", confirmName);
        }
        http.post()
                .uri(BASE + path)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> identify(headers, caller))
                .body(body)
                .retrieve()
                .toBodilessEntity();
    }

    private Map<String, Object> post(String path, Principal caller, Object body) {
        Map<String, Object> answer = http.post()
                .uri(BASE + path)
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> identify(headers, caller))
                .body(body)
                .retrieve()
                .body(new ParameterizedTypeReference<Map<String, Object>>() {});
        return answer == null ? Map.of() : answer;
    }

    /**
     * The internal door's headers: the caller's tenant, account and roles. The owning service binds the
     * roles it is given; a request without them would be a refusal, not an anonymous read.
     */
    private static void identify(HttpHeaders headers, Principal caller) {
        headers.set(TENANT_HEADER, caller.tenant().value().toString());
        headers.set(USER_HEADER, caller.id());
        headers.set(
                ROLES_HEADER, caller.roles().stream().map(Enum::name).sorted().collect(Collectors.joining(",")));
    }

    @Override
    public String toString() {
        return "RemoteMcpAssetClient[" + baseUrl + "]";
    }
}
