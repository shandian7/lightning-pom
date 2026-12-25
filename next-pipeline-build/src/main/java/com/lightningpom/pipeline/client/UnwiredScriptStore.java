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
package com.lightningpom.pipeline.client;

import com.lightningpom.client.RemoteCall;
import com.lightningpom.core.TenantId;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The script library, read over HTTP from the asset-operations service.
 *
 * <p>The library moved to that service with the split. A script that silently read as absent would look
 * like a deleted script rather than a missing wire, so the read answers with the row when the row is there
 * and with an empty answer - never with a guess - when it is not.
 */
public final class UnwiredScriptStore implements ScriptStore {

    /** The service that owns the library. */
    private static final String SERVICE = "asset-operations";

    /** The door: the port's name and the method's name, in the spelling the wiring convention fixes. */
    private static final String PATH = "/internal/script-store/find";

    private final RestClient http;

    public UnwiredScriptStore(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Optional<Script> find(TenantId tenant, UUID id) {
        Script found = RemoteCall.call(
                SERVICE,
                "ScriptStore.find",
                () -> http.post()
                        .uri(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(RemoteCall.TENANT_HEADER, tenant.value().toString())
                        .body(new FindRequest(tenant.value().toString(), id.toString()))
                        .retrieve()
                        .body(Script.class));
        return Optional.ofNullable(found);
    }

    /** The read's request: the tenant the row must belong to, and the row's own id. */
    public record FindRequest(String tenantId, String id) {}

    @Override
    public String toString() {
        return "ScriptStore[" + SERVICE + "]";
    }
}
