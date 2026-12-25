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
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.FileDeleteGateway;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * Taking a released file back off a machine, through the gateway that owns the agent link.
 *
 * <p>Deletion moves no bytes and keeps no ledger, so unlike the push it has no owner beyond the transport: this
 * adapter dials the access gateway's internal door directly rather than routing through asset-operations. The
 * gateway resolves the tenant/agent pair itself and refuses an unknown machine, which is the same answer the
 * operator-facing path gives.
 */
final class RemoteFileDeleteGateway implements FileDeleteGateway {

    private static final String SERVICE = "access-gateway";
    private static final String PATH = "/internal/file-gateway/delete";

    private final RestClient http;

    RemoteFileDeleteGateway(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public void delete(AgentRecord agent, FileDelete delete) {
        RemoteCall.call(
                SERVICE,
                "file-delete",
                () -> http.post()
                        .uri(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new DeleteRequest(
                                new AgentRef(
                                        agent.tenant().value().toString(),
                                        agent.id().value().toString()),
                                delete.rootId(),
                                delete.relativePath()))
                        .retrieve()
                        .toBodilessEntity());
    }

    /** The gateway's own agent reference: both halves of the roster key, then the file. */
    public record AgentRef(String tenantId, String agentId) {}

    public record DeleteRequest(AgentRef agent, String rootId, String relativePath) {}
}
