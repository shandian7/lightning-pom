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
import com.lightningpom.core.port.SessionRegistry;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The read side of the session registry, reached over identity's internal door.
 *
 * <p>This service opens a terminal only while the operator's session is still live, so liveness is the
 * one question it asks. Mutating a session is identity's own job and has no business behind this door;
 * the remaining methods refuse loudly instead of silently pretending to have revoked anything.
 */
public final class RemoteSessionRegistry implements SessionRegistry {

    private final RestClient http;

    public RemoteSessionRegistry(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public boolean isLive(String digest) {
        Flag answer = RemoteCall.call(
                "identity-access",
                "SessionRegistry.isLive",
                () -> http.post()
                        .uri("/internal/identity/session/is-live")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new DigestRequest(digest))
                        .retrieve()
                        .body(Flag.class));
        return answer != null && answer.value();
    }

    @Override
    public void register(UUID id, UUID userId, TenantId tenant, String digest, Instant now) {
        throw readOnly();
    }

    @Override
    public void touch(String digest, Instant now) {
        throw readOnly();
    }

    @Override
    public void move(String digest, TenantId tenant, Instant now) {
        throw readOnly();
    }

    @Override
    public void remove(String digest) {
        throw readOnly();
    }

    @Override
    public int removeInTenant(UUID sessionId, TenantId tenant) {
        throw readOnly();
    }

    @Override
    public int revokeAll(UUID userId) {
        throw readOnly();
    }

    @Override
    public int revokeAllExcept(UUID userId, String digest) {
        throw readOnly();
    }

    @Override
    public int revokeInTenant(UUID userId, TenantId tenant) {
        throw readOnly();
    }

    @Override
    public int revokeTenant(TenantId tenant) {
        throw readOnly();
    }

    @Override
    public List<Session> listInTenant(TenantId tenant, Instant activeSince) {
        throw readOnly();
    }

    @Override
    public int deleteStale(Instant before) {
        throw readOnly();
    }

    private static UnsupportedOperationException readOnly() {
        return new UnsupportedOperationException(
                "asset-operations only reads session liveness; session writes belong to identity-access");
    }

    public record DigestRequest(String digest) {}

    public record Flag(boolean value) {}
}
