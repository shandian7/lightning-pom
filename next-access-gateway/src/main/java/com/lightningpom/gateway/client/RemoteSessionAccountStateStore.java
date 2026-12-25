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
package com.lightningpom.gateway.client;

import com.lightningpom.core.identity.SessionAccountState;
import com.lightningpom.core.identity.SessionAccountStateStore;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The request-level account state, as identity answers it over its internal door.
 *
 * <p>The two gates the edge enforces - the password an administrator chose and the second factor a role demands -
 * are facts about the account, and the account rows belong to identity. The gateway asks rather than reading the
 * tables so the answer has one owner; an absent row is an empty {@link Optional}, which the filter reads as "no
 * live session" exactly as a local store would.
 */
public final class RemoteSessionAccountStateStore implements SessionAccountStateStore {

    private static final String SERVICE = "identity-access";

    private final RestClient http;

    public RemoteSessionAccountStateStore(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Optional<SessionAccountState> findForSession(String sessionDigest, UUID userId) {
        try {
            return Optional.ofNullable(http.post()
                    .uri("/internal/identity/session/account-state")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new AccountStateRequest(sessionDigest, userId.toString()))
                    .retrieve()
                    .onStatus(status -> status.value() == 404, (request, response) -> {})
                    .body(SessionAccountState.class));
        } catch (RuntimeException refused) {
            // Fail closed: the gates cannot be answered, and an unanswered gate does not wave the request through.
            throw new IllegalStateException(
                    "the " + SERVICE + " service could not answer the account state: " + refused.getMessage(), refused);
        }
    }

    public record AccountStateRequest(String digest, String userId) {}
}
