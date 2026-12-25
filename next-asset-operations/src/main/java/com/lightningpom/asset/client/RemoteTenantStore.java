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
package com.lightningpom.asset.client;

import com.lightningpom.client.RemoteCall;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantRecord;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** The tenant registry, reached over identity's internal door. */
public final class RemoteTenantStore implements TenantStore {

    private final RestClient http;

    public RemoteTenantStore(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public void create(TenantId tenant, String displayName, Instant at) {
        RemoteCall.call(
                "identity-access",
                "TenantStore.create",
                () -> http.post()
                        .uri("/internal/identity/tenant/create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new CreateRequest(tenant.toString(), displayName, at.toEpochMilli()))
                        .retrieve()
                        .toBodilessEntity());
    }

    @Override
    public Optional<String> displayNameOf(TenantId tenant) {
        DisplayName answer = RemoteCall.call(
                "identity-access",
                "TenantStore.displayNameOf",
                () -> http.post()
                        .uri("/internal/identity/tenant/display-name")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new TenantRequest(tenant.toString()))
                        .retrieve()
                        .body(DisplayName.class));
        return answer == null ? Optional.empty() : Optional.ofNullable(answer.displayName());
    }

    @Override
    public List<TenantRecord> listAll() {
        List<TenantRecord> answer = RemoteCall.call(
                "identity-access",
                "TenantStore.listAll",
                () -> http.post()
                        .uri("/internal/identity/tenant/list")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of())
                        .retrieve()
                        .body(new ParameterizedTypeReference<List<TenantRecord>>() {}));
        return answer == null ? List.of() : answer;
    }

    @Override
    public TenantStatus statusOf(TenantId tenant) {
        return RemoteCall.call(
                "identity-access",
                "TenantStore.statusOf",
                () -> http.post()
                        .uri("/internal/identity/tenant/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new TenantRequest(tenant.toString()))
                        .retrieve()
                        .body(TenantStatus.class));
    }

    public record TenantRequest(String tenant) {}

    public record CreateRequest(String tenant, String displayName, long nowEpochMillis) {}

    public record DisplayName(String displayName) {}
}
