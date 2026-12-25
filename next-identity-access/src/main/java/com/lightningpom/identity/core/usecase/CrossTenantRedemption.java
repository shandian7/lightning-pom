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
package com.lightningpom.identity.core.usecase;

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
import com.lightningpom.core.pipeline.PipelineTemplateShare;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.saga.SagaCoordinator;
import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.client.PipelineClient;
import com.lightningpom.identity.client.PipelineGrantRequest;
import com.lightningpom.identity.client.PipelineShareClient;
import com.lightningpom.identity.client.PipelineTemplateSummary;
import com.lightningpom.identity.core.usecase.ManageCrossTenantInvitesUseCase.RedeemedInvite;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** Grant and template-share redemption for {@link ManageCrossTenantInvitesUseCase}. */
final class CrossTenantRedemption {

    /** The audit verb a minted grant is filed under. */
    static final String GRANT_CREATE = "pipeline.grant.create";

    /** The audit verb a filed template share is filed under. */
    static final String TEMPLATE_SHARE = "pipeline.template.share";

    /** How many tenants one template may be shared with. */
    static final int MAX_SHARES_PER_TEMPLATE = 50;

    private final CrossTenantInviteStore invites;
    private final PipelineClient pipelines;
    private final PipelineShareClient shares;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SagaCoordinator saga;

    CrossTenantRedemption(
            CrossTenantInviteStore invites,
            PipelineClient pipelines,
            PipelineShareClient shares,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SagaCoordinator saga) {
        this.invites = invites;
        this.pipelines = pipelines;
        this.shares = shares;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.saga = saga;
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
        PipelineGrantRequest request = new PipelineGrantRequest(
                direction,
                invite.issuerTenantId(),
                upstreamDefinitionId,
                downstreamDefinitionId,
                Set.of(PipelineGrant.Scope.TRIGGER),
                true,
                invite.expiresAt().toEpochMilli());
        // The grant is filed in the owning service before the local invite code is consumed. If the claim
        // loses a race or the local transaction cannot commit, the saga's compensating action revokes the
        // grant, so a code that was never used cannot leave a live grant behind. Both attempts are recorded
        // in the saga ledger with the same saga id.
        AtomicReference<PipelineGrant> filed = new AtomicReference<>();
        saga.run(
                UUID.randomUUID(),
                List.of(
                        new SagaCoordinator.Action(
                                "pipeline-grant.create",
                                () -> filed.set(pipelines.createGrant(caller, tenant, request, now)),
                                () -> pipelines.revokeGrant(
                                        caller, tenant, filed.get().id(), now)),
                        new SagaCoordinator.Action(
                                "invite.claim",
                                () -> unitOfWork.run(() -> {
                                    claim(invite, tenant, caller, now);
                                    auditRedemption(
                                            tenant,
                                            caller,
                                            invite,
                                            GRANT_CREATE,
                                            AuditTargets.PIPELINE_GRANT
                                                    + filed.get().id(),
                                            "grantId",
                                            filed.get().id(),
                                            now);
                                    return null;
                                }),
                                () -> {})));
        PipelineGrant grant = filed.get();
        return new RedeemedInvite(InviteType.GRANT, grant.id(), null, invite.issuerTenantId());
    }

    RedeemedInvite redeemShare(Principal caller, TenantId tenant, CrossTenantInvite invite, Instant now) {
        return unitOfWork.run(() -> {
            claim(invite, tenant, caller, now);
            PipelineTemplateSummary template = pipelines
                    .findTemplate(invite.issuerTenantId(), invite.resourceId())
                    .orElseThrow(() -> new PipelineNotFoundException("the shared template no longer exists"));
            pipelines.requirePortableTemplate(invite.issuerTenantId(), template.id());
            if (shares.findByPair(invite.issuerTenantId(), template.id(), tenant.value())
                    .isPresent()) {
                throw new PipelineConflictException("this template is already shared with that tenant", null);
            }
            if (shares.countForTemplate(invite.issuerTenantId(), template.id()) >= MAX_SHARES_PER_TEMPLATE) {
                throw new PipelineLimitExceededException(
                        "a template can be shared with at most " + MAX_SHARES_PER_TEMPLATE + " tenants");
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
                    TEMPLATE_SHARE,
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
