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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.asset.core.docker.DockerRegistryHosts;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.docker.DockerRegistryNotFoundException;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.DockerImageRef;
import com.lightningpom.protocol.DockerPullProgress;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Pulls one image onto one machine, and is the only Docker action that takes long enough to watch.
 *
 * <p>It is deliberately two calls. {@link #prepare} runs on the request thread so a caller who may not
 * manage this machine, or who named a registry their tenant has not recorded, is refused before anything is
 * started; {@link #pull} runs the download on a worker and streams the engine's own progress through the
 * consumer. The second authorization is not redundant: it is what keeps the long-running half honest if it
 * is ever called by a path that skipped the first.
 *
 * <p>Both outcomes enter the chain, which is the one place the Docker actions differ from the container
 * verbs: a pull that failed after ten minutes is exactly what an operator opens the chain to find, and the
 * detail names the reference, the registry, the outcome, the reason class and how long it took. The reason
 * is the control plane's own class - {@code FAILED}, {@code TIMED_OUT}, {@code NOT_SUPPORTED} - never the
 * engine's text, which may carry an address or a credential.
 *
 * <p>Either way the pull itself has finished before the append runs, so a rolled-back bookkeeping cannot
 * un-pull the layers: the method returns or throws its own outcome, and the loss is one tick of
 * {@link AuditGapCounter} plus a structured WARN - the same evidence every gateway-backed use case keeps.
 */
public final class PullImageUseCase {

    public static final Action ACTION = Action.MANAGE_DOCKER;

    public static final String VERB = "docker.image.pull";

    /** Everything the request thread resolved, so the worker does not repeat a lookup the caller could race. */
    public record PreparedPull(
            AgentRecord agent, String image, String registryHost, DockerRegistryCredentials credentials) {

        public PreparedPull {
            if (agent == null || image == null) {
                throw new IllegalArgumentException("a prepared pull needs an agent and an image");
            }
        }
    }

    private static final System.Logger LOG = System.getLogger(PullImageUseCase.class.getName());

    private final AgentStore agents;
    private final DockerRegistryStore registries;
    private final DockerRegistryCipher cipher;
    private final DockerGateway gateways;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public PullImageUseCase(
            AgentStore agents,
            DockerRegistryStore registries,
            DockerRegistryCipher cipher,
            DockerGateway gateways,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this(agents, registries, cipher, gateways, audit, unitOfWork, new AuditGapCounter());
    }

    public PullImageUseCase(
            AgentStore agents,
            DockerRegistryStore registries,
            DockerRegistryCipher cipher,
            DockerGateway gateways,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this.agents = agents;
        this.registries = registries;
        this.cipher = cipher;
        this.gateways = gateways;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
    }

    public PreparedPull prepare(Principal caller, TenantId tenant, AgentId agentId, String image, String registryHost) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        DockerImageRef.require(image);
        AgentRecord agent = DockerReadScope.resolve(agents, tenant, agentId);
        if (registryHost == null || registryHost.isBlank()) {
            // No credential travels, so there is nothing to leak. An anonymous pull from a public registry is
            // left working; the invariant this route enforces is that a secret is only sent where the image says.
            return new PreparedPull(agent, image, null, null);
        }

        String host = DockerRegistryHosts.require(registryHost);
        // The image decides where the bytes come from; the caller decides which credential to attach. If the two
        // name different registries, the engine would send this tenant's Basic header to the image's host - an
        // OPERATOR could name an attacker's registry and read an OWNER's secret out of the request. One authored
        // 400, before the row is opened and before the agent is asked to do anything.
        String imageRegistry = DockerImageRef.registryHost(image);
        if (!host.equals(imageRegistry)) {
            throw new IllegalArgumentException("image " + image + " names registry " + imageRegistry + ", but the"
                    + " request selected " + host + "; a credential is only sent to the registry the image names");
        }

        DockerRegistry registry = registries
                .findByHost(tenant, host)
                .orElseThrow(
                        () -> new DockerRegistryNotFoundException("no registry for host " + host + " in this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, ACTION, ResourceType.DOCKER_REGISTRY, tenant, registry.id(), registry.createdBy());
        return new PreparedPull(agent, image, imageRegistry, cipher.open(registry.secret()));
    }

    public void pull(Principal caller, PreparedPull prepared, Consumer<DockerPullProgress> progress, Instant now) {
        TenantId tenant = prepared.agent().tenant();
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(
                caller,
                ACTION,
                ResourceType.AGENT,
                tenant,
                prepared.agent().id().value(),
                null);
        long started = System.nanoTime();
        try {
            gateways.pull(
                    prepared.agent(), prepared.image(), prepared.registryHost(), prepared.credentials(), progress);
        } catch (DockerRejectedException refused) {
            auditFailure(caller, tenant, prepared, refused.reason().name(), millisSince(started), now);
            throw refused;
        } catch (RuntimeException e) {
            auditFailure(caller, tenant, prepared, "FAILED", millisSince(started), now);
            Failures.rethrow(e);
            return;
        }
        audit(caller, tenant, prepared, "ok", null, millisSince(started), now);
    }

    private void auditFailure(
            Principal caller, TenantId tenant, PreparedPull prepared, String reason, long millis, Instant now) {
        audit(caller, tenant, prepared, "failed", reason, millis, now);
    }

    private void audit(
            Principal caller,
            TenantId tenant,
            PreparedPull prepared,
            String result,
            String reason,
            long millis,
            Instant now) {
        List<Object> pairs = new ArrayList<>();
        pairs.add("image");
        pairs.add(prepared.image());
        if (prepared.registryHost() != null) {
            pairs.add("registry");
            pairs.add(prepared.registryHost());
        }
        pairs.add("result");
        pairs.add(result);
        if (reason != null) {
            pairs.add("reason");
            pairs.add(reason);
        }
        pairs.add("millis");
        pairs.add(millis);
        String detail = AuditDetails.of(pairs.toArray());
        try {
            unitOfWork.run(() -> audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    VERB,
                    AuditTargets.AGENT + prepared.agent().id(),
                    detail,
                    now)));
        } catch (RuntimeException rolledBack) {
            // The pull has finished (or failed) either way; this line is the only evidence the chain lost
            // the row - and the failure row is the one an operator opens the chain to find.
            AuditGapSupport.record(
                    auditGaps,
                    LOG,
                    "action=" + VERB + " agentId=" + prepared.agent().id() + " tenant=" + tenant,
                    rolledBack);
        }
    }

    private static long millisSince(long startedNanos) {
        return Math.max(0, (System.nanoTime() - startedNanos) / 1_000_000);
    }
}
