package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.invite.CrossTenantInvite;
import com.lightningpom.core.invite.CrossTenantInvite.InviteType;
import com.lightningpom.core.invite.CrossTenantInvite.OfferedSide;
import com.lightningpom.core.invite.CrossTenantInviteStore;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineTemplate;
import com.lightningpom.core.pipeline.PipelineTemplatePortability;
import com.lightningpom.core.pipeline.PipelineTemplateShare;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore;
import com.lightningpom.core.pipeline.PipelineTemplateStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ManageCrossTenantInvitesUseCase.RedeemedInvite;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/** Grant and template-share redemption for {@link ManageCrossTenantInvitesUseCase}. */
final class CrossTenantRedemption {

    private final CrossTenantInviteStore invites;
    private final ManagePipelineGrantsUseCase grants;
    private final PipelineTemplateShareStore shares;
    private final PipelineTemplateStore templates;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    CrossTenantRedemption(
            CrossTenantInviteStore invites,
            ManagePipelineGrantsUseCase grants,
            PipelineTemplateShareStore shares,
            PipelineTemplateStore templates,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.invites = invites;
        this.grants = grants;
        this.shares = shares;
        this.templates = templates;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    RedeemedInvite redeemGrant(
            Principal caller, TenantId tenant, CrossTenantInvite invite, UUID localDefinitionId, Instant now) {
        if (localDefinitionId == null) {
            throw new IllegalArgumentException("localDefinitionId is required to redeem a grant invite");
        }
        // Owned side and direction come from the grant domain: INBOUND means this tenant owns the downstream
        // definition, OUTBOUND the upstream one. The issuer's offered side therefore decides which end the
        // local definition takes.
        boolean issuerOwnsUpstream = invite.offeredSide() == OfferedSide.UPSTREAM;
        UUID upstreamDefinitionId = issuerOwnsUpstream ? invite.resourceId() : localDefinitionId;
        UUID downstreamDefinitionId = issuerOwnsUpstream ? localDefinitionId : invite.resourceId();
        PipelineGrant.Direction direction =
                issuerOwnsUpstream ? PipelineGrant.Direction.INBOUND : PipelineGrant.Direction.OUTBOUND;
        return unitOfWork.run(() -> {
            claim(invite, tenant, caller, now);
            // Reused wholesale: own-side existence, counterparty resolution, pair uniqueness, audit and the
            // still-pending approval state all stay where the grant domain already decides them.
            PipelineGrant grant = grants.create(
                    caller,
                    tenant,
                    new ManagePipelineGrantsUseCase.GrantRequest(
                            direction,
                            invite.issuerTenantId(),
                            upstreamDefinitionId,
                            downstreamDefinitionId,
                            Set.of(PipelineGrant.Scope.TRIGGER),
                            true,
                            invite.expiresAt().toEpochMilli()),
                    now);
            auditRedemption(
                    tenant,
                    caller,
                    invite,
                    ManagePipelineGrantsUseCase.CREATE,
                    AuditTargets.PIPELINE_GRANT + grant.id(),
                    "grantId",
                    grant.id(),
                    now);
            return new RedeemedInvite(InviteType.GRANT, grant.id(), null, invite.issuerTenantId());
        });
    }

    RedeemedInvite redeemShare(Principal caller, TenantId tenant, CrossTenantInvite invite, Instant now) {
        return unitOfWork.run(() -> {
            claim(invite, tenant, caller, now);
            PipelineTemplate template = templates
                    .find(invite.issuerTenantId(), invite.resourceId())
                    .orElseThrow(() -> new PipelineNotFoundException("the shared template no longer exists"));
            PipelineTemplatePortability.requirePortable(template.stages());
            if (shares.findByPair(invite.issuerTenantId(), template.id(), tenant.value())
                    .isPresent()) {
                throw new PipelineConflictException("this template is already shared with that tenant", null);
            }
            if (shares.countForTemplate(invite.issuerTenantId(), template.id())
                    >= ManagePipelineTemplateSharesUseCase.MAX_SHARES_PER_TEMPLATE) {
                throw new PipelineLimitExceededException("a template can be shared with at most "
                        + ManagePipelineTemplateSharesUseCase.MAX_SHARES_PER_TEMPLATE + " tenants");
            }
            // The row lives in the issuer's tenant exactly as a directly filed share would; the recipient
            // approves it through the ordinary share approval route. Receiving a template means being able
            // to instantiate it, so both scopes travel with the invite.
            PipelineTemplateShare share = new PipelineTemplateShare(
                    UUID.randomUUID(),
                    invite.issuerTenantId(),
                    template.id(),
                    tenant.value(),
                    Set.of(PipelineTemplateShare.Scope.READ, PipelineTemplateShare.Scope.INSTANTIATE),
                    true,
                    invite.expiresAt(),
                    invite.issuerUserId(),
                    null,
                    now,
                    now);
            shares.create(share);
            auditRedemption(
                    tenant,
                    caller,
                    invite,
                    ManagePipelineTemplateSharesUseCase.SHARE,
                    AuditTargets.PIPELINE_TEMPLATE_SHARE + share.id(),
                    "templateId",
                    template.id(),
                    now);
            return new RedeemedInvite(InviteType.TEMPLATE_SHARE, null, share.id(), invite.issuerTenantId());
        });
    }

    void claim(CrossTenantInvite invite, TenantId tenant, Principal caller, Instant now) {
        // value() is already the uuid; only the store's user column stays textual.
        if (invites.redeem(invite.id(), tenant.value(), caller.id(), now) != 1) {
            // Lost the race the conditional update exists to settle; the use was never consumed.
            throw new PipelineConflictException("this invite code was claimed or expired by somebody else", null);
        }
    }

    void auditRedemption(
            TenantId redeemer,
            Principal caller,
            CrossTenantInvite invite,
            String action,
            String target,
            String entityKey,
            UUID entityId,
            Instant now) {
        // Both sides keep the same event, the same target and the two actor ids: neither tenant's chain is
        // complete without the other's row.
        String detail = AuditDetails.of(
                entityKey,
                entityId.toString(),
                "counterpartyTenantId",
                invite.issuerTenantId().toString(),
                "issuerUserId",
                invite.issuerUserId(),
                "redeemerUserId",
                caller.id(),
                "outcome",
                "redeem");
        audit.append(AuditEvent.of(redeemer, caller.id(), action, target, detail, now));
        audit.append(AuditEvent.of(new TenantId(invite.issuerTenantId()), caller.id(), action, target, detail, now));
    }

    static void requireCrossTenant(com.lightningpom.core.pipeline.PipelineFeatures features) {
        if (!features.crossTenant()) {
            throw new IllegalArgumentException("cross-tenant invites are disabled");
        }
    }

    static String inviteTarget(CrossTenantInvite invite) {
        return invite.inviteType() == InviteType.GRANT
                ? AuditTargets.PIPELINE_GRANT + invite.id()
                : AuditTargets.PIPELINE_TEMPLATE_SHARE + invite.id();
    }
}
