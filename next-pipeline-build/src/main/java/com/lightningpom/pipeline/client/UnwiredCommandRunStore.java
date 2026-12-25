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
 * The command-run rows, read over HTTP from the asset-operations service.
 *
 * <p>The rows moved to that service with the split, so the pipeline service asks for them across the
 * boundary instead of holding an adapter of its own. The read is a POST because the request names a tenant
 * and a row: a GET would put a tenant id in a path the caller does not own.
 *
 * <p>An absent row is an empty answer rather than a failure - that is what the port's own type says - and
 * every other refusal becomes an {@link IllegalStateException} naming the service and the operation, so a
 * stage that dispatched a command learns that the other side failed rather than that the command never
 * existed.
 */
public final class UnwiredCommandRunStore implements CommandRunStore {

    /** The service that owns the rows. */
    private static final String SERVICE = "asset-operations";

    /** The door: the port's name and the method's name, in the spelling the wiring convention fixes. */
    private static final String PATH = "/internal/command-run-store/find";

    private final RestClient http;

    public UnwiredCommandRunStore(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Optional<CommandRun> find(TenantId tenant, UUID id) {
        CommandRun found = RemoteCall.call(
                SERVICE,
                "CommandRunStore.find",
                () -> http.post()
                        .uri(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(RemoteCall.TENANT_HEADER, tenant.value().toString())
                        .body(new FindRequest(tenant.value().toString(), id.toString()))
                        .retrieve()
                        .body(CommandRun.class));
        return Optional.ofNullable(found);
    }

    /** The read's request: the tenant the row must belong to, and the row's own id. */
    public record FindRequest(String tenantId, String id) {}

    @Override
    public String toString() {
        return "CommandRunStore[" + SERVICE + "]";
    }
}
