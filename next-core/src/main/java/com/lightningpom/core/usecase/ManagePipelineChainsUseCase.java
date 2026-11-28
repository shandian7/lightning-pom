package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineChainConflictException;
import com.lightningpom.core.pipeline.PipelineChainEvent;
import com.lightningpom.core.pipeline.PipelineChainInvalidException;
import com.lightningpom.core.pipeline.PipelineChainStore;
import com.lightningpom.core.pipeline.PipelineChainTrigger;
import com.lightningpom.core.pipeline.PipelineChainValidator;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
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
    private final PipelineStore definitions;
    private final PipelineDefinitionRevisionStore revisions;
    private final PipelineFeatures features;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ManagePipelineChainsUseCase(
            PipelineChainStore chains,
            PipelineStore definitions,
            PipelineDefinitionRevisionStore revisions,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.chains = chains;
        this.definitions = definitions;
        this.revisions = revisions;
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
        PipelineDefinition upstream = requireDefinition(tenant, upstreamDefinitionId);
        PipelineDefinition downstream = requireDefinition(tenant, request.downstreamDefinitionId());
        PipelineChainTrigger existing = chains.findByEdge(
                        tenant.value(),
                        upstreamDefinitionId,
                        downstream.id(),
                        request.onStatus() == null ? PipelineChainTrigger.OnStatus.SUCCEEDED : request.onStatus())
                .orElse(null);
        if (existing != null && existing.deletedAt() == null) {
            throw new PipelineChainConflictException("pipeline chain edge already exists");
        }
        PipelineChainTrigger chain = new PipelineChainTrigger(
                existing == null ? UUID.randomUUID() : existing.id(),
                tenant.value(),
                upstream.id(),
                downstream.id(),
                request.downstreamDefinitionVersion(),
                request.parameterMapping(),
                request.onStatus() == null ? PipelineChainTrigger.OnStatus.SUCCEEDED : request.onStatus(),
                request.whenExpression() == null || request.whenExpression().isBlank()
                        ? null
                        : request.whenExpression().trim(),
                request.onBusy() == null ? PipelineChainTrigger.OnBusy.SKIP : request.onBusy(),
                request.queueTtlSeconds() == null ? 3600 : request.queueTtlSeconds(),
                null,
                request.enabled() == null || request.enabled(),
                caller.id(),
                existing == null ? now : existing.createdAt(),
                caller.id(),
                now,
                null);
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
        PipelineDefinition downstream = requireDefinition(
                tenant,
                request.downstreamDefinitionId() == null
                        ? current.downstreamDefinitionId()
                        : request.downstreamDefinitionId());
        PipelineChainTrigger chain = new PipelineChainTrigger(
                current.id(),
                current.tenantId(),
                current.upstreamDefinitionId(),
                downstream.id(),
                request.downstreamDefinitionVersion() == null
                        ? current.downstreamDefinitionVersion()
                        : request.downstreamDefinitionVersion(),
                request.parameterMapping() == null ? current.parameterMapping() : request.parameterMapping(),
                request.onStatus() == null ? current.onStatus() : request.onStatus(),
                request.whenExpression() == null
                        ? current.whenExpression()
                        : request.whenExpression().isBlank()
                                ? null
                                : request.whenExpression().trim(),
                request.onBusy() == null ? current.onBusy() : request.onBusy(),
                request.queueTtlSeconds() == null ? current.queueTtlSeconds() : request.queueTtlSeconds(),
                null,
                request.enabled() == null ? current.enabled() : request.enabled(),
                current.createdBy(),
                current.createdAt(),
                caller.id(),
                now,
                null);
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
        if (definitions.findRun(tenant.value(), runId).isEmpty()) {
            throw new PipelineNotFoundException("pipeline run not found");
        }
        return chains.events(tenant.value(), runId, page);
    }

    private void validate(PipelineDefinition upstream, PipelineDefinition downstream, PipelineChainTrigger chain) {
        PipelineDefinitionOptions downstreamOptions = downstream.options();
        if (chain.downstreamDefinitionVersion() != null) {
            PipelineDefinitionSnapshot revision = revisions
                    .findSnapshot(chain.tenantId(), downstream.id(), chain.downstreamDefinitionVersion())
                    .orElseThrow(
                            () -> new PipelineChainInvalidException("downstream definition revision does not exist"));
            features.requireDefinition(revision.options().formatVersion());
            downstreamOptions = revision.options();
        }
        PipelineChainValidator.validate(upstream, downstream, downstreamOptions, chain);
        List<PipelineChainTrigger> graph = new ArrayList<>(chains.graph(chain.tenantId()));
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

    private PipelineChainTrigger require(TenantId tenant, UUID chainId) {
        return chains.find(tenant.value(), chainId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline chain not found"));
    }

    private PipelineDefinition requireDefinition(TenantId tenant, UUID definitionId) {
        return definitions
                .findDefinition(tenant.value(), definitionId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline definition not found"));
    }

    private static String details(PipelineChainTrigger chain) {
        return AuditDetails.of(
                "chainId", chain.id().toString(),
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
            Boolean enabled) {}
}
