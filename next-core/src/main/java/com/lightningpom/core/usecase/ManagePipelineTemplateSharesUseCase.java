package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDraft;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineParameterResolver;
import com.lightningpom.core.pipeline.PipelineTemplate;
import com.lightningpom.core.pipeline.PipelineTemplateBindingCatalog;
import com.lightningpom.core.pipeline.PipelineTemplateBindingInvalidException;
import com.lightningpom.core.pipeline.PipelineTemplatePortability;
import com.lightningpom.core.pipeline.PipelineTemplatePortability.Binding;
import com.lightningpom.core.pipeline.PipelineTemplatePortability.ResourceType;
import com.lightningpom.core.pipeline.PipelineTemplatePortable;
import com.lightningpom.core.pipeline.PipelineTemplateShare;
import com.lightningpom.core.pipeline.PipelineTemplateShare.Scope;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore.Direction;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore.State;
import com.lightningpom.core.pipeline.PipelineTemplateStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Cross-tenant template sharing (§17.7.5, §17.10.4). The owner files a share naming the recipient and
 * a scope; the recipient's administrator approves it; either side may revoke. Only the portable view
 * ever crosses the boundary, and instantiation rebinds every placeholder to a resource of the
 * receiving tenant before the ordinary graph and reference validation runs.
 */
public final class ManagePipelineTemplateSharesUseCase {

    /** The one definition-creation seam, so the share lifecycle stays testable without a full validator. */
    @FunctionalInterface
    public interface DefinitionCreator {
        PipelineDefinition createFromTemplate(Principal caller, TenantId tenant, PipelineDraft draft, Instant now);
    }

    public static final Action ACTION = Action.MANAGE_PIPELINE_TEMPLATES;
    public static final String SHARE = "pipeline.template.share";
    public static final String APPROVE = "pipeline.template.approve";
    public static final String REVOKE = "pipeline.template.revoke";

    /** §17.7.5: one template may be shared with at most fifty tenants. */
    public static final int MAX_SHARES_PER_TEMPLATE = 50;

    private final PipelineTemplateShareStore shares;
    private final PipelineTemplateStore templates;
    private final TenantStore tenants;
    private final PipelineTemplateBindingCatalog catalog;
    private final DefinitionCreator pipelines;
    private final PipelineFeatures features;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ManagePipelineTemplateSharesUseCase(
            PipelineTemplateShareStore shares,
            PipelineTemplateStore templates,
            TenantStore tenants,
            PipelineTemplateBindingCatalog catalog,
            DefinitionCreator pipelines,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.shares = shares;
        this.templates = templates;
        this.tenants = tenants;
        this.catalog = catalog;
        this.pipelines = pipelines;
        this.features = features;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public PipelineTemplateShare create(
            Principal caller,
            TenantId tenant,
            UUID templateId,
            UUID granteeTenantId,
            Set<Scope> scopes,
            Long expiresAtEpochMillis,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireCrossTenantTemplates();
        if (granteeTenantId == null) {
            throw new PipelineTemplateBindingInvalidException("granteeTenantId is required");
        }
        if (tenant.value().equals(granteeTenantId)) {
            throw new PipelineTemplateBindingInvalidException("a template share must name another tenant");
        }
        if (tenants.displayNameOf(new TenantId(granteeTenantId)).isEmpty()) {
            throw new PipelineTemplateBindingInvalidException("grantee tenant does not exist");
        }
        PipelineTemplate template = requireTemplate(tenant.value(), templateId);
        PipelineTemplatePortability.requirePortable(template.stages());
        requireWithinSize(template);
        Set<Scope> effectiveScopes = scopes == null || scopes.isEmpty() ? Set.of(Scope.READ) : Set.copyOf(scopes);
        Instant expiresAt = expiresAtEpochMillis == null ? null : Instant.ofEpochMilli(expiresAtEpochMillis);
        if (expiresAt != null && !expiresAt.isAfter(now)) {
            throw new PipelineTemplateBindingInvalidException("expiresAt must be in the future");
        }
        if (shares.findByPair(tenant.value(), templateId, granteeTenantId).isPresent()) {
            throw new PipelineConflictException("this template is already shared with that tenant", null);
        }
        if (shares.countForTemplate(tenant.value(), templateId) >= MAX_SHARES_PER_TEMPLATE) {
            throw new PipelineLimitExceededException("a template can be shared with at most 50 tenants");
        }
        PipelineTemplateShare share = new PipelineTemplateShare(
                UUID.randomUUID(),
                tenant.value(),
                templateId,
                granteeTenantId,
                effectiveScopes,
                true,
                expiresAt,
                caller.id(),
                null,
                now,
                now);
        unitOfWork.run(() -> {
            shares.create(share);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    SHARE,
                    AuditTargets.PIPELINE_TEMPLATE_SHARE + share.id(),
                    details(share, templateId),
                    now));
            return null;
        });
        return share;
    }

    public PageResult<PipelineTemplateShare> list(
            Principal caller, TenantId tenant, Direction direction, State state, PageRequest page, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        List<PipelineTemplateShare> rows =
                shares.shares(tenant.value(), direction == null ? Direction.OUTBOUND : direction).stream()
                        .filter(share -> matches(share, state, now))
                        .toList();
        int from = (int) Math.min(page.offset(), rows.size());
        int to = Math.min(from + page.size(), rows.size());
        return PageResult.of(rows.subList(from, to), rows.size(), page);
    }

    private static boolean matches(PipelineTemplateShare share, State state, Instant now) {
        if (state == null) {
            return true;
        }
        return switch (state) {
            case PENDING -> share.enabled() && !share.approved() && !share.expiredAt(now);
            case APPROVED -> share.enabled() && share.approved() && !share.expiredAt(now);
            case REVOKED -> !share.enabled();
            case EXPIRED -> share.enabled() && share.expiredAt(now);
        };
    }

    /** The recipient approves; the owner is told through an audit row on its own chain. */
    public PipelineTemplateShare approve(Principal caller, TenantId tenant, UUID shareId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireCrossTenantTemplates();
        PipelineTemplateShare share = shares.findReceived(tenant.value(), shareId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline template share not found"));
        if (share.approved()) {
            return share;
        }
        if (!share.enabled()) {
            throw new PipelineTemplateBindingInvalidException("this template share has been revoked");
        }
        if (share.expiredAt(now)) {
            throw new PipelineTemplateBindingInvalidException("this template share has expired");
        }
        unitOfWork.run(() -> {
            if (!shares.approve(tenant.value(), shareId, caller.id(), now)) {
                throw new PipelineConflictException("template share approval lost a race", null);
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    APPROVE,
                    AuditTargets.PIPELINE_TEMPLATE_SHARE + shareId,
                    AuditDetails.of(
                            "templateId", share.templateId().toString(),
                            "counterpartyTenantId", share.tenantId().toString()),
                    now));
            audit.append(AuditEvent.of(
                    new TenantId(share.tenantId()),
                    caller.id(),
                    APPROVE,
                    AuditTargets.PIPELINE_TEMPLATE_SHARE + shareId,
                    AuditDetails.of(
                            "templateId", share.templateId().toString(),
                            "counterpartyTenantId", tenant.value().toString()),
                    now));
            return null;
        });
        return shares.findAcrossSides(tenant.value(), shareId).orElse(share);
    }

    /** Either side revokes; definitions already instantiated keep running. */
    public PipelineTemplateShare revoke(Principal caller, TenantId tenant, UUID shareId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        PipelineTemplateShare share = shares.findAcrossSides(tenant.value(), shareId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline template share not found"));
        if (!share.enabled()) {
            return share;
        }
        unitOfWork.run(() -> {
            if (!shares.revoke(tenant.value(), shareId, now)) {
                return null;
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    REVOKE,
                    AuditTargets.PIPELINE_TEMPLATE_SHARE + shareId,
                    AuditDetails.of(
                            "templateId",
                            share.templateId().toString(),
                            "counterpartyTenantId",
                            share.tenantId().equals(tenant.value())
                                    ? share.granteeTenantId().toString()
                                    : share.tenantId().toString()),
                    now));
            audit.append(AuditEvent.of(
                    new TenantId(share.tenantId().equals(tenant.value()) ? share.granteeTenantId() : share.tenantId()),
                    caller.id(),
                    REVOKE,
                    AuditTargets.PIPELINE_TEMPLATE_SHARE + shareId,
                    AuditDetails.of(
                            "templateId", share.templateId().toString(),
                            "counterpartyTenantId", tenant.value().toString()),
                    now));
            return null;
        });
        return shares.findAcrossSides(tenant.value(), shareId).orElse(share);
    }

    /** The portable view of one share the caller received. */
    public PipelineTemplatePortable portable(Principal caller, TenantId tenant, UUID shareId, Instant now) {
        return portable(caller, tenant, requireVisibleShare(tenant, shareId, now), now);
    }

    /**
     * The portable view reachable from {@code GET /pipeline-templates/{id}}: only a recipient with an
     * approved share sees anything, and only the placeholder shape.
     */
    public PipelineTemplatePortable portableForTemplate(
            Principal caller, TenantId tenant, UUID templateId, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        PipelineTemplateShare share = shares.findVisibleForGrantee(tenant.value(), templateId, now)
                .filter(candidate -> candidate.visibleAt(now))
                .orElseThrow(() -> new PipelineNotFoundException("pipeline template not found"));
        return portable(caller, tenant, share, now);
    }

    /** Approved shares are library entries too; their bodies stay portable and their owner stays opaque. */
    public List<VisibleTemplate> visibleTemplates(Principal caller, TenantId tenant, String name, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        if (!features.crossTenantTemplates()) {
            return List.of();
        }
        String filter = name == null ? "" : name.trim();
        return shares.shares(tenant.value(), Direction.INBOUND).stream()
                .filter(share -> share.visibleAt(now))
                .map(share -> requireTemplate(share.tenantId(), share.templateId()))
                .filter(template ->
                        filter.isEmpty() || template.name().toLowerCase().contains(filter.toLowerCase()))
                .sorted((left, right) -> right.updatedAt().compareTo(left.updatedAt()))
                .map(template -> new VisibleTemplate(
                        shares.findVisibleForGrantee(tenant.value(), template.id(), now)
                                .orElseThrow()
                                .id(),
                        template,
                        PipelineTemplatePortability.portable(template)))
                .toList();
    }

    public PipelineDefinition instantiate(
            Principal caller,
            TenantId tenant,
            UUID shareId,
            String name,
            String description,
            List<Binding> bindings,
            Instant now) {
        return instantiate(caller, tenant, shareId, name, description, true, bindings, Map.of(), now);
    }

    public PipelineDefinition instantiateForTemplate(
            Principal caller,
            TenantId tenant,
            UUID templateId,
            String name,
            String description,
            Boolean enabled,
            List<Binding> bindings,
            Map<String, Object> parameterValues,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireCrossTenantTemplates();
        PipelineTemplateShare share = shares.findVisibleForGrantee(tenant.value(), templateId, now)
                .filter(candidate -> candidate.visibleAt(now))
                .orElseThrow(() -> new PipelineNotFoundException("pipeline template not found"));
        return instantiate(caller, tenant, share.id(), name, description, enabled, bindings, parameterValues, now);
    }

    private PipelineDefinition instantiate(
            Principal caller,
            TenantId tenant,
            UUID shareId,
            String name,
            String description,
            Boolean enabled,
            List<Binding> bindings,
            Map<String, Object> parameterValues,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireCrossTenantTemplates();
        PipelineTemplateShare share = requireVisibleShare(tenant, shareId, now);
        if (!share.instantiableAt(now)) {
            throw new PipelineTemplateBindingInvalidException("this share does not grant instantiation");
        }
        PipelineTemplate template = requireTemplate(share.tenantId(), share.templateId());
        bindAndValidate(tenant, template, bindings);
        List<com.lightningpom.core.pipeline.PipelineStageSnapshot> bound =
                PipelineTemplatePortability.bind(template.stages(), bindings);
        PipelineDraft draft = new PipelineDraft(
                name,
                description == null ? template.description() : description,
                enabled == null || enabled,
                bound.stream().map(PipelineDraft.Stage::from).toList(),
                PipelineParameterResolver.withDefaults(template.options(), parameterValues));
        PipelineDefinition created = pipelines.createFromTemplate(caller, tenant, draft, now);
        unitOfWork.run(() -> {
            audit.append(AuditEvent.of(
                    new TenantId(share.tenantId()),
                    caller.id(),
                    SHARE,
                    AuditTargets.PIPELINE_TEMPLATE_SHARE + share.id(),
                    AuditDetails.of(
                            "templateId", template.id().toString(),
                            "counterpartyTenantId", tenant.value().toString(),
                            "definitionId", created.id().toString(),
                            "outcome", "instantiate"),
                    now));
            return null;
        });
        return created;
    }

    public record VisibleTemplate(UUID shareId, PipelineTemplate template, PipelineTemplatePortable portable) {}

    private PipelineTemplatePortable portable(
            Principal caller, TenantId tenant, PipelineTemplateShare share, Instant now) {
        PipelineTemplate template = requireTemplate(share.tenantId(), share.templateId());
        unitOfWork.run(() -> {
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    SHARE,
                    AuditTargets.PIPELINE_TEMPLATE_SHARE + share.id(),
                    AuditDetails.of(
                            "templateId", share.templateId().toString(),
                            "counterpartyTenantId", share.tenantId().toString(),
                            "outcome", "preview"),
                    now));
            audit.append(AuditEvent.of(
                    new TenantId(share.tenantId()),
                    caller.id(),
                    SHARE,
                    AuditTargets.PIPELINE_TEMPLATE_SHARE + share.id(),
                    AuditDetails.of(
                            "templateId", share.templateId().toString(),
                            "counterpartyTenantId", tenant.value().toString(),
                            "outcome", "preview"),
                    now));
            return null;
        });
        return requireWithinSize(template, PipelineTemplatePortability.portable(template));
    }

    /** A portable body larger than 4 MiB is refused before it is stored or handed to another tenant. */
    private static void requireWithinSize(PipelineTemplate template) {
        requireWithinSize(template, null);
    }

    private static <T> T requireWithinSize(PipelineTemplate template, T portable) {
        int bytes = PipelineJson.writeStages(template.stages()).getBytes(StandardCharsets.UTF_8).length;
        if (bytes > 4 * 1024 * 1024) {
            throw new PipelineLimitExceededException("portable template exceeds 4 MiB");
        }
        return portable;
    }

    private PipelineTemplateShare requireVisibleShare(TenantId tenant, UUID shareId, Instant now) {
        PipelineTemplateShare share = shares.findReceived(tenant.value(), shareId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline template share not found"));
        if (!share.visibleAt(now)) {
            throw new PipelineTemplateBindingInvalidException("this template share is not active");
        }
        return share;
    }

    private PipelineTemplate requireTemplate(UUID tenantId, UUID templateId) {
        return templates
                .find(tenantId, templateId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline template " + templateId + " not found"));
    }

    private void bindAndValidate(TenantId tenant, PipelineTemplate template, List<Binding> bindings) {
        Set<String> required = PipelineTemplatePortability.placeholders(template.stages());
        Map<String, Binding> provided = new LinkedHashMap<>();
        for (Binding binding : bindings == null ? List.<Binding>of() : bindings) {
            if (provided.put(binding.placeholder(), binding) != null) {
                throw new PipelineTemplateBindingInvalidException(
                        "placeholder " + binding.placeholder() + " is bound twice");
            }
        }
        Set<String> missing = new LinkedHashSet<>(required);
        missing.removeAll(provided.keySet());
        Set<String> unknown = new LinkedHashSet<>(provided.keySet());
        unknown.removeAll(required);
        if (!missing.isEmpty() || !unknown.isEmpty()) {
            throw new PipelineTemplateBindingInvalidException(
                    "resource bindings do not cover the template: missing=" + missing + " unknown=" + unknown);
        }
        for (String placeholder : required) {
            Binding binding = provided.get(placeholder);
            ResourceType expected = PipelineTemplatePortability.slots(template.stages()).stream()
                    .filter(slot -> slot.placeholder().equals(placeholder))
                    .map(PipelineTemplatePortability.Slot::resourceType)
                    .findFirst()
                    .orElseThrow();
            if (binding.resourceType() != expected) {
                throw new PipelineTemplateBindingInvalidException(
                        "placeholder " + placeholder + " needs a " + expected + " binding");
            }
            requireTenantResource(tenant, binding);
        }
    }

    private void requireTenantResource(TenantId tenant, Binding binding) {
        if (!catalog.exists(tenant, binding.resourceType(), binding.resourceId())) {
            throw new PipelineTemplateBindingInvalidException("binding " + binding.placeholder() + " names a "
                    + binding.resourceType() + " that does not belong to this tenant");
        }
    }

    private void requireCrossTenantTemplates() {
        if (!features.crossTenantTemplates()) {
            throw new PipelineTemplateBindingInvalidException("cross-tenant template sharing is disabled");
        }
    }

    private static String details(PipelineTemplateShare share, UUID templateId) {
        return AuditDetails.of(
                "templateId", templateId.toString(),
                "counterpartyTenantId", share.granteeTenantId().toString(),
                "direction", "OUTBOUND",
                "scopes", share.scopes().stream().map(Enum::name).sorted().toList(),
                "enabled", share.enabled(),
                "expiresAtEpochMillis",
                        share.expiresAt() == null ? null : share.expiresAt().toEpochMilli());
    }
}
