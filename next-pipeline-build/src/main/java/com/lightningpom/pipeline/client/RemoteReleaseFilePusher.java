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
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.port.ReleaseFilePusher;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The rollback's file push, answered by asset-operations.
 *
 * <p>The bytes travel base64 in the body because the owner has to spool them before it can measure and push:
 * the contract is the same one the gateway's own file door uses, so there is only one shape of upload in the
 * platform. A big backup therefore costs memory at both ends - the alternative, a second transfer ledger here,
 * costs correctness.
 */
final class RemoteReleaseFilePusher implements ReleaseFilePusher {

    private static final String SERVICE = "asset-operations";
    private static final String PATH = "/internal/asset-release/push";

    private final RestClient http;

    RemoteReleaseFilePusher(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public void push(
            Principal caller,
            TenantId tenant,
            AgentId agent,
            UUID transferId,
            String rootId,
            String relativePath,
            long sizeBytes,
            String sha256Hex,
            boolean replaceExisting,
            Instant now,
            byte[] content) {
        RemoteCall.call(
                SERVICE,
                "release-push",
                () -> http.post()
                        .uri(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .headers(headers -> RemoteCall.identify(headers, caller))
                        .body(new PushRequest(
                                tenant.value().toString(),
                                agent.value().toString(),
                                transferId.toString(),
                                rootId.toString(),
                                relativePath,
                                sizeBytes,
                                sha256Hex,
                                replaceExisting,
                                Base64.getEncoder().encodeToString(content),
                                now.toString()))
                        .retrieve()
                        .toBodilessEntity());
    }

    /** Who stands in, which machine, which file, and the bytes under the digest the caller already measured. */
    public record PushRequest(
            String tenant,
            String agentId,
            String transferId,
            String rootId,
            String relativePath,
            long sizeBytes,
            String sha256Hex,
            boolean replaceExisting,
            String contentBase64,
            String now) {}
}
