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
import com.lightningpom.core.port.FilePullGateway.FilePull;
import com.lightningpom.core.port.FilePullGateway.Pulled;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * Taking a file off a machine, over HTTP from the asset-operations service.
 *
 * <p>The file channel moved to that service with the split. The two doors are two different questions and
 * stay two: {@code pull} addresses a managed machine, while {@code pull-from-runner} addresses a runner's
 * read-only artifact tree, and a runner is not dispatchable.
 *
 * <p>A refusal from the other side is an {@link IllegalStateException} naming the service and the
 * operation, so a release that cannot pull says so in its own step log rather than looking like a machine
 * that refused.
 */
public final class UnwiredPullFileUseCase implements PullFileUseCase {

    /** The service that owns the file channel. */
    private static final String SERVICE = "asset-operations";

    /** The door for a managed machine. */
    private static final String PULL = "/internal/pull-file-use-case/pull";

    /** The door for a runner's read-only artifact tree. */
    private static final String PULL_FROM_RUNNER = "/internal/pull-file-use-case/pull-from-runner";

    private final RestClient http;

    public UnwiredPullFileUseCase(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Pulled pull(Principal caller, TenantId tenant, AgentId id, FilePull pull, Instant now) {
        return pull(PULL, "PullFileUseCase.pull", caller, tenant, id, pull, now);
    }

    @Override
    public Pulled pullFromRunner(Principal caller, TenantId tenant, AgentId id, FilePull pull, Instant now) {
        return pull(PULL_FROM_RUNNER, "PullFileUseCase.pullFromRunner", caller, tenant, id, pull, now);
    }

    private Pulled pull(
            String path, String operation, Principal caller, TenantId tenant, AgentId id, FilePull pull, Instant now) {
        Pulled pulled = RemoteCall.call(
                SERVICE,
                operation,
                () -> http.post()
                        .uri(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .headers(headers -> RemoteCall.identify(headers, caller))
                        .body(new PullRequest(
                                caller.id(),
                                tenant.value().toString(),
                                id.value().toString(),
                                pull.transferId(),
                                pull.rootId(),
                                pull.relativePath(),
                                pull.destination().toString(),
                                now.toString()))
                        .retrieve()
                        .body(Pulled.class));
        if (pulled == null) {
            throw new IllegalStateException(SERVICE + " answered " + operation + " with no file");
        }
        return pulled;
    }

    /**
     * The pull's request: who asks, which tenant and machine, which file, and where the answer is to be
     * published. The destination travels as text because a path is a path on the machine that publishes it.
     */
    public record PullRequest(
            String callerId,
            String tenantId,
            String agentId,
            String transferId,
            String rootId,
            String relativePath,
            String destination,
            String now) {}

    @Override
    public String toString() {
        return "PullFileUseCase[" + SERVICE + "]";
    }
}
