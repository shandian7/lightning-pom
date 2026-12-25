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

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.variable.TenantVariable;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** The system-config service, reached over its internal door for the tenant variables. */
public final class RemoteTenantVariableClient implements TenantVariableClient {

    private final RestClient http;
    private final String baseUrl;

    public RemoteTenantVariableClient(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public PageResult<TenantVariable> page(Principal caller, PageRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("current", request.current());
        body.put("size", request.size());
        return http.post()
                .uri("/internal/tenant-variable-client/page")
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> identify(headers, caller))
                .body(body)
                .retrieve()
                .body(new ParameterizedTypeReference<PageResult<TenantVariable>>() {});
    }

    @Override
    public TenantVariable set(Principal caller, String key, String value, boolean secret, Instant now) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("key", key);
        body.put("value", value);
        body.put("secret", secret);
        body.put("nowEpochMillis", now.toEpochMilli());
        return http.post()
                .uri("/internal/tenant-variable-client/set")
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> identify(headers, caller))
                .body(body)
                .retrieve()
                .body(TenantVariable.class);
    }

    @Override
    public boolean delete(Principal caller, String key, Instant now) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("key", key);
        body.put("nowEpochMillis", now.toEpochMilli());
        Deleted answer = http.post()
                .uri("/internal/tenant-variable-client/delete")
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> identify(headers, caller))
                .body(body)
                .retrieve()
                .body(Deleted.class);
        return answer != null && answer.removed();
    }

    private static void identify(org.springframework.http.HttpHeaders headers, Principal caller) {
        headers.set(RemoteAssetClient.TENANT_HEADER, caller.tenant().value().toString());
        headers.set(RemoteAssetClient.USER_HEADER, caller.id());
        headers.set(
                "X-LightningPom-Roles",
                caller.roles().stream().map(Enum::name).sorted().collect(java.util.stream.Collectors.joining(",")));
    }

    /** The delete answer: whether there was a row to remove. */
    public record Deleted(boolean removed) {}

    @Override
    public String toString() {
        return "RemoteTenantVariableClient[" + baseUrl + "]";
    }
}
