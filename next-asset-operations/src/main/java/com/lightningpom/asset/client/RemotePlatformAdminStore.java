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
import com.lightningpom.core.security.PlatformAdminStore;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** The platform-administrator list, reached over identity's internal door. */
public final class RemotePlatformAdminStore implements PlatformAdminStore {

    private final RestClient http;

    public RemotePlatformAdminStore(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public boolean exists(UUID userId) {
        Flag answer = RemoteCall.call(
                "identity-access",
                "PlatformAdminStore.exists",
                () -> http.post()
                        .uri("/internal/identity/platform-admin/exists")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new UserRequest(userId.toString()))
                        .retrieve()
                        .body(Flag.class));
        return answer != null && answer.value();
    }

    @Override
    public List<UUID> list() {
        List<UUID> answer = RemoteCall.call(
                "identity-access",
                "PlatformAdminStore.list",
                () -> http.post()
                        .uri("/internal/identity/platform-admin/list")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new Object())
                        .retrieve()
                        .body(new ParameterizedTypeReference<List<UUID>>() {}));
        return answer == null ? List.of() : answer;
    }

    @Override
    public void grant(UUID userId, String actor, Instant now) {
        RemoteCall.call(
                "identity-access",
                "PlatformAdminStore.grant",
                () -> http.post()
                        .uri("/internal/identity/platform-admin/grant")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new GrantRequest(userId.toString(), actor, now.toEpochMilli()))
                        .retrieve()
                        .toBodilessEntity());
    }

    @Override
    public void revokeUnlessLast(UUID userId) {
        RemoteCall.call(
                "identity-access",
                "PlatformAdminStore.revokeUnlessLast",
                () -> http.post()
                        .uri("/internal/identity/platform-admin/revoke")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new UserRequest(userId.toString()))
                        .retrieve()
                        .toBodilessEntity());
    }

    public record UserRequest(String userId) {}

    public record GrantRequest(String userId, String actor, long nowEpochMillis) {}

    public record Flag(boolean value) {}
}
