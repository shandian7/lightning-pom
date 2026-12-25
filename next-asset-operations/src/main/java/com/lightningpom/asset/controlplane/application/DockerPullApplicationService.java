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
package com.lightningpom.asset.controlplane.application;

import com.lightningpom.asset.controlplane.docker.DockerPullRegistry;
import com.lightningpom.asset.controlplane.docker.DockerPullService;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The application boundary for watching an image pull: the two routes that start one and read it back.
 *
 * <p>The registry that holds a running pull's newest state lives with the worker that drives it, and its answer
 * type used to travel straight out of the controller. That made the HTTP response depend on an in-memory
 * adapter's record - the same field list, serialized by accident rather than by a decision. The mapping belongs
 * here: the route answers a view whose components are picked one by one, and the adapter can change shape
 * without a JSON contract changing with it.
 *
 * <p>Authorization stays in {@link DockerPullService} - the watch route used to ignore its caller and this layer
 * does not move that bound, only the translation. The pull identifier arrives as text because the path is text;
 * a malformed one is refused here, before the registry is asked, exactly as it was refused at the boundary.
 */
@Component
public final class DockerPullApplicationService {

    private final DockerPullService pulls;

    public DockerPullApplicationService(DockerPullService pulls) {
        this.pulls = pulls;
    }

    /** Starts a pull and answers the id to watch; a refusal is still the request's refusal, not a later failure. */
    public UUID start(Principal caller, TenantId tenant, AgentId agentId, String image, String registryHost) {
        return pulls.start(caller, tenant, agentId, image, registryHost);
    }

    /** One pull's newest state, scoped to the caller's tenant and machine. */
    public PullView view(Principal caller, TenantId tenant, AgentId agentId, String pullId) {
        return PullView.of(pulls.view(caller, tenant, agentId, Uuids.pull(pullId)));
    }

    /**
     * A pull as the watch route answers it: the same components the registry holds, with the state as the name a
     * client reads rather than as an adapter enum.
     */
    public record PullView(
            UUID id,
            TenantId tenant,
            AgentId agent,
            String image,
            String state,
            String status,
            long current,
            long total,
            String reason,
            Instant updatedAt) {

        static PullView of(DockerPullRegistry.PullView view) {
            return new PullView(
                    view.id(),
                    view.tenant(),
                    view.agent(),
                    view.image(),
                    view.state().name(),
                    view.status(),
                    view.current(),
                    view.total(),
                    view.reason(),
                    view.updatedAt());
        }
    }
}
