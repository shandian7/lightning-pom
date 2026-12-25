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
package com.lightningpom.asset.controlplane.docker;

import com.lightningpom.asset.core.usecase.PullImageUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.DockerRejectedException.Reason;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.usecase.ListDockerContainersUseCase;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Starts a pull on a worker and lets the caller watch it through {@link DockerPullRegistry}.
 *
 * <p>The request thread does the authorization, the image bound and the registry lookup - through
 * {@link PullImageUseCase#prepare} - so a refused pull is still a refused HTTP request and never a 202 that
 * fails a second later. Everything after that is the worker's, including the audit row for both outcomes.
 */
public final class DockerPullService {

    private final PullImageUseCase pulls;
    private final DockerPullRegistry registry;
    private final DockerPullExecutor executor;

    public DockerPullService(PullImageUseCase pulls, DockerPullRegistry registry, DockerPullExecutor executor) {
        this.pulls = pulls;
        this.registry = registry;
        this.executor = executor;
    }

    public UUID start(Principal caller, TenantId tenant, AgentId agentId, String image, String registryHost) {
        PullImageUseCase.PreparedPull prepared = pulls.prepare(caller, tenant, agentId, image, registryHost);
        Instant now = Instant.now();
        // A repeated POST for the same image on the same machine observes the running pull. Starting a second one
        // would download the same layers twice and leave two entries an operator has to tell apart.
        Optional<DockerPullRegistry.PullView> running = registry.findRunning(tenant, agentId, image, now);
        if (running.isPresent()) {
            return running.get().id();
        }
        UUID pullId = UUID.randomUUID();
        registry.start(pullId, tenant, agentId, image, now);
        try {
            executor.submit(PermissionContext.capture(() -> run(caller, prepared, pullId)));
        } catch (RuntimeException _) {
            // The entry exists before the worker does, so a refusal has to close it. Leaving it RUNNING was the
            // permanent row: nothing was ever going to move it.
            registry.fail(pullId, "FAILED", Instant.now());
            throw new DockerRejectedException(Reason.FAILED, "no worker accepted the pull; try again");
        }
        return pullId;
    }

    public DockerPullRegistry.PullView view(Principal caller, TenantId tenant, AgentId agentId, UUID pullId) {
        // The caller argument used to be ignored, so any signed-in account in the tenant - including OBSERVER,
        // which READ_DOCKER excludes - could read a pull by knowing its uuid.
        RoleBasedAuthorizer.require(caller, ListDockerContainersUseCase.ACTION, tenant);
        RoleBasedAuthorizer.requireRow(
                caller, ListDockerContainersUseCase.ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        return registry.find(tenant, agentId, pullId, Instant.now())
                .orElseThrow(() -> new DockerPullNotFoundException("no such pull for this agent"));
    }

    private void run(Principal caller, PullImageUseCase.PreparedPull prepared, UUID pullId) {
        try {
            pulls.pull(caller, prepared, tick -> registry.progress(pullId, tick, Instant.now()), Instant.now());
            registry.succeed(pullId, Instant.now());
        } catch (DockerRejectedException refused) {
            registry.fail(pullId, refused.reason().name(), Instant.now());
        } catch (RuntimeException e) {
            registry.fail(pullId, bounded(e), Instant.now());
        }
    }

    /**
     * One line of cause for the pull view's reason field: the operator who started the pull should see
     * why it failed, not a constant that only restates the state they already read. Newlines flatten so
     * one view row stays one row.
     */
    private static String bounded(Throwable cause) {
        String message = cause.getMessage();
        String text = (message == null ? "" : message)
                .replace("\r", " ")
                .replace("\n", " ")
                .strip();
        if (text.isEmpty()) {
            return cause.getClass().getSimpleName();
        }
        return text.length() > 160 ? text.substring(0, 160) : text;
    }
}
