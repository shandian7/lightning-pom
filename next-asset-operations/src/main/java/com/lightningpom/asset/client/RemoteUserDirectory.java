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
import com.lightningpom.core.security.Role;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** Account names and roles, reached over identity's internal door. */
public final class RemoteUserDirectory implements UserDirectory {

    private final RestClient http;

    public RemoteUserDirectory(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public String nameOf(String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        return namesOf(List.of(userId)).get(userId);
    }

    @Override
    public Map<String, String> namesOf(Collection<String> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Map<String, String> answer = RemoteCall.call(
                "identity-access",
                "UserDirectory.namesOf",
                () -> http.post()
                        .uri("/internal/identity/user/names")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new NamesRequest(List.copyOf(userIds)))
                        .retrieve()
                        .body(new ParameterizedTypeReference<Map<String, String>>() {}));
        return answer == null ? Map.of() : answer;
    }

    @Override
    public Set<Role> rolesOf(UUID userId, TenantId tenant) {
        Set<Role> answer = RemoteCall.call(
                "identity-access",
                "UserDirectory.rolesOf",
                () -> http.post()
                        .uri("/internal/identity/user/roles")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new RolesRequest(userId.toString(), tenant.toString()))
                        .retrieve()
                        .body(new ParameterizedTypeReference<Set<Role>>() {}));
        return answer == null ? Set.of() : answer;
    }

    public record NamesRequest(List<String> ids) {}

    public record RolesRequest(String userId, String tenant) {}
}
