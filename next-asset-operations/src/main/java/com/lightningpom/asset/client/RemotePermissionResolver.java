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
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** One caller's effective permissions, reached over identity's internal door. */
public final class RemotePermissionResolver implements PermissionResolver {

    private final RestClient http;

    public RemotePermissionResolver(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public PermissionSnapshot resolve(TenantId tenant, String userId) {
        return RemoteCall.call(
                "identity-access",
                "PermissionResolver.resolve",
                () -> http.post()
                        .uri("/internal/identity/permission/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new PermissionRequest(tenant.toString(), userId))
                        .retrieve()
                        .body(PermissionSnapshot.class));
    }

    @Override
    public boolean isManaged(TenantId tenant, String userId) {
        Flag answer = RemoteCall.call(
                "identity-access",
                "PermissionResolver.isManaged",
                () -> http.post()
                        .uri("/internal/identity/permission/is-managed")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new PermissionRequest(tenant.toString(), userId))
                        .retrieve()
                        .body(Flag.class));
        return answer != null && answer.value();
    }

    public record PermissionRequest(String tenant, String userId) {}

    public record Flag(boolean value) {}
}
