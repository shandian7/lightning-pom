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
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

/**
 * Taking an artifact off a runner through the gateway that holds the socket.
 *
 * <p>The answer is bytes plus the size and digest the agent declared; this side publishes them at the destination
 * the caller named, which keeps the "who vouches for these bytes" rule in one place - the agent's own statement,
 * carried rather than recomputed here.
 */
final class RemoteFilePullGateway implements FilePullGateway {

    private static final String SERVICE = "access-gateway";

    private final RestClient http;

    RemoteFilePullGateway(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Pulled pull(AgentRecord agent, FilePull pull) {
        ResponseEntity<byte[]> answer = RemoteCall.call(
                SERVICE,
                "FilePullGateway.pull",
                () -> http.post()
                        .uri("/internal/file-gateway/pull")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new PullRequest(
                                new AgentRef(
                                        agent.tenant().value().toString(),
                                        agent.id().value().toString()),
                                pull.transferId(),
                                pull.rootId(),
                                pull.relativePath()))
                        .retrieve()
                        .toEntity(byte[].class));
        String size = answer.getHeaders().getFirst("X-LightningPom-File-Size");
        String sha = answer.getHeaders().getFirst("X-LightningPom-File-Sha256");
        if (size == null || sha == null) {
            throw new IllegalStateException("the gateway's pull answer carried no size or digest");
        }
        Path destination = Objects.requireNonNull(pull.destination(), "pull destination");
        try {
            byte[] body = answer.getBody();
            byte[] bytes = body == null ? new byte[0] : body;
            Files.write(destination, bytes);
        } catch (IOException failed) {
            throw new IllegalStateException("the pulled file could not be published", failed);
        }
        return new Pulled(destination, Long.parseLong(size), OpaqueBytes.fromHex(sha));
    }

    /** The gateway's agent reference plus the file to fetch; no destination - the bytes come back here. */
    public record AgentRef(String tenantId, String agentId) {}

    public record PullRequest(AgentRef agent, String transferId, String rootId, String relativePath) {}
}
