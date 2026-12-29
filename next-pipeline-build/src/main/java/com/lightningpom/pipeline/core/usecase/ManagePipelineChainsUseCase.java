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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineGrantValidator;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.pipeline.PipelineChainConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineChainValidator;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantExpiredException;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Tenant-local chain configuration and chain-event reads. */
public final class ManagePipelineChainsUseCase {

    public static final Action ACTION = Action.MANAGE_PIPELINE_CHAINS;
    public static final String CREATE = "pipeline.chain.create";
    public static final String UPDATE = "pipeline.chain.update";
    public static final String DELETE = "pipeline.chain.delete";

    private final PipelineChainStore chains;
    private final PipelineDefinitionQueries definitions;
    private final PipelineRunQueries runs;
    private final PipelineDefinitionRevisionStore revisions;
    private final PipelineGrantStore grants;
    private final PipelineFeatures features;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ManagePipelineChainsUseCase(
            PipelineChainStore chains,
            PipelineDefinitionQueries definitions,
            PipelineRunQueries runs,
            PipelineDefinitionRevisionStore revisions,
            PipelineGrantStore grants,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.chains = chains;
        this.definitions = definitions;
        this.runs = runs;
        this.revisions = revisions;
        this.grants = grants;
        this.features = features;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public List<PipelineChainTrigger> view(Principal caller, TenantId tenant, UUID definitionId) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        requireDefinition(tenant, definitionId);
        return chains.chains(tenant.value(), definitionId);
    }

    public PipelineChainTrigger create(
            Principal caller, TenantId tenant, UUID upstreamDefinitionId, ChainRequest request, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        features.requireChains();
        if (request == null || request.downstreamDefinitionId() == null) {
            throw new PipelineChainInvalidException("downstreamDefinitionId is required");
        }
        PipelineGrant grant = requireGrant(tenant, request.grantId(), now);
        TenantId downstreamTenant = grant == null ? tenant : new TenantId(grant.counterpartyTenantId());
        PipelineDefinition upstream = requireDefinition(tenant, upstreamDefinitionId);
        PipelineDefinition downstream = requireDefinition(downstreamTenant, request.downstreamDefinitionId());
        PipelineChainTrigger existing = chains.findByEdge(
                        tenant.value(),
                        upstreamDefinitionId,
                        downstream.id(),
                        request.onStatus() == null ? PipelineChainTrigger.OnStatus.SUCCEEDED : request.onStatus())
                .orElse(null);
        if (existing != null && existing.deletedAt() == null) {
            throw new PipelineChainConflictException("pipeline chain edge already exists");
        }
        PipelineChainTrigger chain = newChain(
                existing == null ? UUID.randomUUID() : existing.id(),
                tenant.value(),
                upstream.id(),
                downstream.id(),
                request,
                grant == null ? null : grant.id(),
                caller.id(),
                existing == null ? now : existing.createdAt(),
                caller.id(),
                now);
        validate(upstream, downstream, chain);
        unitOfWork.run(() -> {
            chains.create(chain);
            audit.append(AuditEvent.of(
                    tenant, caller.id(), CREATE, AuditTargets.PIPELINE_CHAIN + chain.id(), details(chain), now));
            return null;
        });
        return require(tenant, chain.id());
    }

    public PipelineChainTrigger update(
            Principal caller, TenantId tenant, UUID chainId, ChainRequest request, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        features.requireChains();
        if (request == null) {
            throw new PipelineChainInvalidException("pipeline chain body is required");
        }
        PipelineChainTrigger current = require(tenant, chainId);
        PipelineGrant grant = requireGrant(tenant, current.grantId(), now);
        TenantId downstreamTenant = grant == null ? tenant : new TenantId(grant.counterpartyTenantId());
        PipelineDefinition downstream = requireDefinition(
                downstreamTenant,
                request.downstreamDefinitionId() == null
                        ? current.downstreamDefinitionId()
                        : request.downstreamDefinitionId());
        PipelineChainTrigger chain =
                replaceChain(current, downstream.id(), request, grant == null ? null : grant.id(), caller.id(), now);
        PipelineDefinition upstream = requireDefinition(tenant, current.upstreamDefinitionId());
        validate(upstream, downstream, chain);
        unitOfWork.run(() -> {
            if (!chains.update(chain)) {
                throw new PipelineChainConflictException("pipeline chain changed concurrently");
            }
            audit.append(AuditEvent.of(
                    tenant, caller.id(), UPDATE, AuditTargets.PIPELINE_CHAIN + chain.id(), details(chain), now));
            return null;
        });
        return require(tenant, chain.id());
    }

    public void delete(Principal caller, TenantId tenant, UUID chainId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        features.requireChains();
        PipelineChainTrigger chain = require(tenant, chainId);
        unitOfWork.run(() -> {
            if (!chains.delete(tenant.value(), chainId, now)) {
                throw new PipelineNotFoundException("pipeline chain not found");
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    DELETE,
                    AuditTargets.PIPELINE_CHAIN + chainId,
                    AuditDetails.of(
                            "chainId", chainId.toString(),
                            "upstreamDefinitionId", chain.upstreamDefinitionId().toString(),
                            "downstreamDefinitionId",
                                    chain.downstreamDefinitionId().toString()),
                    now));
            return null;
        });
    }

    public PageResult<PipelineChainEvent> events(Principal caller, TenantId tenant, UUID runId, PageRequest page) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        if (runs.findRun(tenant.value(), runId).isEmpty()) {
            throw new PipelineNotFoundException("pipeline run not found");
        }
        return chains.events(tenant.value(), runId, page);
    }

    public PageResult<PipelineChainEvent> chainEvents(
            Principal caller, TenantId tenant, UUID chainId, PageRequest page) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        require(tenant, chainId);
        return chains.eventsForChain(tenant.value(), chainId, page);
    }

    private void validate(PipelineDefinition upstream, PipelineDefinition downstream, PipelineChainTrigger chain) {
        PipelineDefinitionOptions downstreamOptions = requireRevisionOptions(downstream, chain);
        PipelineChainValidator.validate(upstream, downstream, downstreamOptions, chain);
        assertGraphAccepts(chain, downstream.tenantId());
    }

    /** The downstream options the chain actually targets: its pinned revision's, or the definition's current. */
    private PipelineDefinitionOptions requireRevisionOptions(
            PipelineDefinition downstream, PipelineChainTrigger chain) {
        if (chain.downstreamDefinitionVersion() == null) {
            return downstream.options();
        }
        PipelineDefinitionSnapshot revision = revisions
                .findSnapshot(downstream.tenantId(), downstream.id(), chain.downstreamDefinitionVersion())
                .orElseThrow(() -> new PipelineChainInvalidException("downstream definition revision does not exist"));
        features.requireDefinition(revision.options().formatVersion());
        return revision.options();
    }

    private void assertGraphAccepts(PipelineChainTrigger chain, UUID downstreamTenant) {
        List<PipelineChainTrigger> graph = new ArrayList<>(chains.graph(chain.tenantId()));
        if (chain.grantId() != null) {
            // §17.8.2: save-time cycle detection runs over both authorized definition sets, so a granted
            // edge cannot close a loop that the counterparty's own edges complete.
            graph.addAll(chains.graph(downstreamTenant));
        }
        graph.removeIf(item -> item.id().equals(chain.id()));
        graph.add(chain);
        PipelineChainValidator.validateGraph(graph);
        boolean duplicate = graph.stream()
                .anyMatch(item -> !item.id().equals(chain.id())
                        && item.upstreamDefinitionId().equals(chain.upstreamDefinitionId())
                        && item.downstreamDefinitionId().equals(chain.downstreamDefinitionId())
                        && item.onStatus() == chain.onStatus());
        if (duplicate) {
            throw new PipelineChainConflictException("pipeline chain edge already exists");
        }
    }

    /** Assembles a create-time trigger; the long list is the record's own constructor contract. */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    private static PipelineChainTrigger newChain(
            UUID id,
            UUID tenantId,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId,
            ChainRequest request,
            UUID grantId,
            String createdBy,
            Instant createdAt,
            String updatedBy,
            Instant now) {
        return new PipelineChainTrigger(
                id,
                tenantId,
                upstreamDefinitionId,
                downstreamDefinitionId,
                request.downstreamDefinitionVersion(),
                request.parameterMapping(),
                request.onStatus() == null ? PipelineChainTrigger.OnStatus.SUCCEEDED : request.onStatus(),
                blankToNull(request.whenExpression()),
                request.onBusy() == null ? PipelineChainTrigger.OnBusy.SKIP : request.onBusy(),
                request.queueTtlSeconds() == null ? 3600 : request.queueTtlSeconds(),
                grantId,
                request.enabled() == null || request.enabled(),
                createdBy,
                createdAt,
                updatedBy,
                now,
                null);
    }

    /** Re-applies a patch body onto the stored row: an absent field keeps the current value. */
    private static PipelineChainTrigger replaceChain(
            PipelineChainTrigger current,
            UUID downstreamDefinitionId,
            ChainRequest request,
            UUID grantId,
            String updatedBy,
            Instant now) {
        return new PipelineChainTrigger(
                current.id(),
                current.tenantId(),
                current.upstreamDefinitionId(),
                downstreamDefinitionId,
                coalesce(request.downstreamDefinitionVersion(), current.downstreamDefinitionVersion()),
                coalesce(request.parameterMapping(), current.parameterMapping()),
                coalesce(request.onStatus(), current.onStatus()),
                request.whenExpression() == null ? current.whenExpression() : blankToNull(request.whenExpression()),
                coalesce(request.onBusy(), current.onBusy()),
                coalesce(request.queueTtlSeconds(), current.queueTtlSeconds()),
                grantId,
                request.enabled() == null ? current.enabled() : request.enabled(),
                current.createdBy(),
                current.createdAt(),
                updatedBy,
                now,
                null);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static <T> T coalesce(T first, T second) {
        return first == null ? second : first;
    }

    private PipelineChainTrigger require(TenantId tenant, UUID chainId) {
        return chains.find(tenant.value(), chainId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline chain not found"));
    }

    /**
     * Resolves the grant a cross-tenant chain references, or null for a same-tenant edge. §17.8.2: the
     * chain must reference this tenant's OUTBOUND mirror, both mirrors must be approved, enabled and
     * unexpired, and the edge must be exactly the granted pair.
     */
    private PipelineGrant requireGrant(TenantId tenant, UUID grantId, Instant now) {
        if (grantId == null) {
            return null;
        }
        if (!features.crossTenant()) {
            throw new PipelineChainInvalidException("cross-tenant pipeline chains are disabled");
        }
        PipelineGrant outbound = grants.find(tenant.value(), grantId)
                .orElseThrow(() -> new PipelineGrantInvalidException("pipeline grant does not exist in this tenant"));
        if (outbound.direction() != PipelineGrant.Direction.OUTBOUND) {
            throw new PipelineGrantInvalidException("a chain references its own tenant's OUTBOUND grant mirror");
        }
        if (!outbound.triggerableAt(now)) {
            throw new PipelineGrantInvalidException("pipeline grant is not approved or not enabled");
        }
        PipelineGrant inbound =
                grants.find(outbound.counterpartyTenantId(), grantId).orElse(null);
        var blocker = PipelineGrantValidator.triggerBlocker(
                outbound,
                inbound,
                tenant.value(),
                outbound.upstreamDefinitionId(),
                outbound.downstreamDefinitionId(),
                now);
        if (blocker.isPresent()) {
            if ("GRANT_EXPIRED".equals(blocker.get())) {
                throw new PipelineGrantExpiredException("pipeline grant has expired");
            }
            throw new PipelineGrantInvalidException("pipeline grant does not cover this chain");
        }
        return outbound;
    }

    private PipelineDefinition requireDefinition(TenantId tenant, UUID definitionId) {
        return definitions
                .findDefinition(tenant.value(), definitionId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline definition not found"));
    }

    private static String details(PipelineChainTrigger chain) {
        return chain.grantId() == null
                ? AuditDetails.of(
                        "chainId", chain.id().toString(),
                        "upstreamDefinitionId", chain.upstreamDefinitionId().toString(),
                        "downstreamDefinitionId", chain.downstreamDefinitionId().toString(),
                        "onStatus", chain.onStatus().name(),
                        "onBusy", chain.onBusy().name(),
                        "enabled", chain.enabled())
                : AuditDetails.of(
                        "chainId", chain.id().toString(),
                        "grantId", chain.grantId().toString(),
                        "upstreamDefinitionId", chain.upstreamDefinitionId().toString(),
                        "downstreamDefinitionId", chain.downstreamDefinitionId().toString(),
                        "onStatus", chain.onStatus().name(),
                        "onBusy", chain.onBusy().name(),
                        "enabled", chain.enabled());
    }

    public record ChainRequest(
            UUID downstreamDefinitionId,
            Integer downstreamDefinitionVersion,
            Map<String, String> parameterMapping,
            PipelineChainTrigger.OnStatus onStatus,
            String whenExpression,
            PipelineChainTrigger.OnBusy onBusy,
            Integer queueTtlSeconds,
            Boolean enabled,
            UUID grantId) {}
}
