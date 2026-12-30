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
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantInvalidException;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Cross-tenant pipeline grants (§17.8.2): the downstream tenant files an INBOUND application, the
 * counterparty approves it into an OUTBOUND mirror under the same grant id, and revoking either side
 * disables both. Triggers are re-validated against both mirrors at dispatch time.
 */
public final class ManagePipelineGrantsUseCase {

    public static final Action ACTION = Action.MANAGE_PIPELINE_GRANTS;
    public static final String CREATE = "pipeline.grant.create";
    public static final String APPROVE = "pipeline.grant.approve";
    public static final String REVOKE = "pipeline.grant.revoke";

    private final PipelineGrantStore grants;
    private final PipelineDefinitionQueries definitions;
    private final TenantStore tenants;
    private final PipelineFeatures features;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ManagePipelineGrantsUseCase(
            PipelineGrantStore grants,
            PipelineDefinitionQueries definitions,
            TenantStore tenants,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.grants = grants;
        this.definitions = definitions;
        this.tenants = tenants;
        this.features = features;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public PageResult<PipelineGrant> list(
            Principal caller,
            TenantId tenant,
            PipelineGrant.Direction direction,
            UUID counterpartyTenantId,
            PageRequest page) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        return grants.grants(tenant.value(), direction, counterpartyTenantId, page);
    }

    public PipelineGrant create(Principal caller, TenantId tenant, GrantRequest request, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireCrossTenant();
        GrantRequest body = Objects.requireNonNull(request, "request");
        PipelineGrant.Direction direction = direction(body);
        TenantId counterparty = counterparty(tenant, body);
        requirePairedDefinitions(body);
        Set<PipelineGrant.Scope> scopes = scopes(body);
        Long expiresAtEpochMillis = expiry(body, now);
        requireResolvableDefinitions(tenant, body, direction);
        requireFreshGrant(tenant, direction, counterparty, body);
        PipelineGrant grant = new PipelineGrant(
                UUID.randomUUID(),
                tenant.value(),
                direction,
                counterparty.value(),
                body.upstreamDefinitionId(),
                body.downstreamDefinitionId(),
                scopes,
                body.enabled() == null || body.enabled(),
                expiresAtEpochMillis == null ? null : Instant.ofEpochMilli(expiresAtEpochMillis),
                caller.id(),
                null,
                now,
                now);
        unitOfWork.run(() -> {
            grants.create(grant);
            audit.append(AuditEvent.of(
                    tenant, caller.id(), CREATE, AuditTargets.PIPELINE_GRANT + grant.id(), details(grant), now));
            return null;
        });
        return grant;
    }

    private static PipelineGrant.Direction direction(GrantRequest body) {
        return body.direction() == null ? PipelineGrant.Direction.INBOUND : body.direction();
    }

    private TenantId counterparty(TenantId tenant, GrantRequest body) {
        if (body.counterpartyTenantId() == null) {
            throw new PipelineGrantInvalidException("counterpartyTenantId is required");
        }
        TenantId counterparty = new TenantId(body.counterpartyTenantId());
        if (counterparty.value().equals(tenant.value())) {
            throw new PipelineGrantInvalidException("a grant cannot stay within one tenant");
        }
        if (tenants.displayNameOf(counterparty).isEmpty()) {
            throw new PipelineGrantInvalidException("counterparty tenant does not exist");
        }
        return counterparty;
    }

    private static void requirePairedDefinitions(GrantRequest body) {
        if (body.upstreamDefinitionId() == null || body.downstreamDefinitionId() == null) {
            throw new PipelineGrantInvalidException("upstream and downstream definitions are required");
        }
        if (body.upstreamDefinitionId().equals(body.downstreamDefinitionId())) {
            throw new PipelineGrantInvalidException("a grant cannot cover one definition on both sides");
        }
    }

    private static Set<PipelineGrant.Scope> scopes(GrantRequest body) {
        return body.scopes() == null || body.scopes().isEmpty()
                ? Set.of(PipelineGrant.Scope.TRIGGER)
                : Set.copyOf(body.scopes());
    }

    private static Long expiry(GrantRequest body, Instant now) {
        if (body.expiresAtEpochMillis() != null && body.expiresAtEpochMillis() <= now.toEpochMilli()) {
            throw new PipelineGrantInvalidException("expiresAt must be in the future");
        }
        return body.expiresAtEpochMillis();
    }

    private void requireResolvableDefinitions(TenantId tenant, GrantRequest body, PipelineGrant.Direction direction) {
        // The side this tenant owns is validated locally; the counterparty's definition id is only a
        // reference here and gets validated when that tenant approves, so an unknown id never leaks
        // whether it exists.
        definitions
                .findDefinition(tenant.value(), ownDefinitionId(body, direction))
                .orElseThrow(() -> new PipelineGrantInvalidException("own-side definition does not exist"));
        if (definitions
                .findDefinition(tenant.value(), counterpartyDefinitionId(body, direction))
                .isPresent()) {
            throw new PipelineGrantInvalidException("the counterparty definition id resolves inside this tenant");
        }
    }

    private static UUID ownDefinitionId(GrantRequest body, PipelineGrant.Direction direction) {
        return direction == PipelineGrant.Direction.INBOUND
                ? body.downstreamDefinitionId()
                : body.upstreamDefinitionId();
    }

    private static UUID counterpartyDefinitionId(GrantRequest body, PipelineGrant.Direction direction) {
        return direction == PipelineGrant.Direction.INBOUND
                ? body.upstreamDefinitionId()
                : body.downstreamDefinitionId();
    }

    private void requireFreshGrant(
            TenantId tenant, PipelineGrant.Direction direction, TenantId counterparty, GrantRequest body) {
        if (grants.findByScope(
                        tenant.value(),
                        direction,
                        counterparty.value(),
                        body.upstreamDefinitionId(),
                        body.downstreamDefinitionId())
                .isPresent()) {
            throw new PipelineGrantInvalidException("a grant for this pair already exists");
        }
    }

    /** The counterparty approves: their side's definitions are validated here, and the mirror is filed. */
    public PipelineGrant approve(Principal caller, TenantId tenant, UUID grantId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        requireCrossTenant();
        PipelineGrant origin = grants.findByCounterparty(tenant.value(), grantId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline grant not found"));
        PipelineGrant existingMirror = grants.find(tenant.value(), grantId).orElse(null);
        if (existingMirror != null) {
            // Idempotent replay of the same approval.
            return existingMirror;
        }
        UUID ownDefinitionId = origin.direction() == PipelineGrant.Direction.INBOUND
                ? origin.upstreamDefinitionId()
                : origin.downstreamDefinitionId();
        PipelineDefinition own = definitions
                .findDefinition(tenant.value(), ownDefinitionId)
                .orElseThrow(() -> new PipelineGrantInvalidException("own-side definition does not exist"));
        if (!own.enabled()) {
            throw new PipelineGrantInvalidException("own-side definition is disabled");
        }
        PipelineGrant mirror = new PipelineGrant(
                origin.id(),
                tenant.value(),
                origin.direction() == PipelineGrant.Direction.INBOUND
                        ? PipelineGrant.Direction.OUTBOUND
                        : PipelineGrant.Direction.INBOUND,
                origin.tenantId(),
                origin.upstreamDefinitionId(),
                origin.downstreamDefinitionId(),
                origin.scopes(),
                origin.enabled(),
                origin.expiresAt(),
                caller.id(),
                caller.id(),
                now,
                now);
        PipelineGrant approvedOrigin = new PipelineGrant(
                origin.id(),
                origin.tenantId(),
                origin.direction(),
                origin.counterpartyTenantId(),
                origin.upstreamDefinitionId(),
                origin.downstreamDefinitionId(),
                origin.scopes(),
                origin.enabled(),
                origin.expiresAt(),
                origin.createdBy(),
                caller.id(),
                origin.createdAt(),
                now);
        unitOfWork.run(() -> {
            grants.create(mirror);
            grants.update(approvedOrigin);
            // Both sides audit the same grant id: neither tenant's chain is complete without the other's row.
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    APPROVE,
                    AuditTargets.PIPELINE_GRANT + grantId,
                    AuditDetails.of(
                            "grantId", grantId.toString(),
                            "counterpartyTenantId", origin.tenantId().toString()),
                    now));
            audit.append(AuditEvent.of(
                    new TenantId(origin.tenantId()),
                    caller.id(),
                    APPROVE,
                    AuditTargets.PIPELINE_GRANT + grantId,
                    AuditDetails.of(
                            "grantId", grantId.toString(),
                            "counterpartyTenantId", tenant.value().toString()),
                    now));
            return null;
        });
        return mirror;
    }

    /** Either side revokes: both mirrors stop future triggers; runs already created are left alone. */
    public PipelineGrant revoke(Principal caller, TenantId tenant, UUID grantId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        PipelineGrant own = grants.find(tenant.value(), grantId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline grant not found"));
        UUID counterpartyTenantId = own.counterpartyTenantId();
        return unitOfWork.run(() -> {
            PipelineGrant lockedOwn;
            PipelineGrant lockedCounterparty;
            if (tenant.value().compareTo(counterpartyTenantId) <= 0) {
                lockedOwn = grants.findForUpdate(tenant.value(), grantId)
                        .orElseThrow(() -> new PipelineNotFoundException("pipeline grant not found"));
                lockedCounterparty =
                        grants.findForUpdate(counterpartyTenantId, grantId).orElse(null);
            } else {
                lockedCounterparty =
                        grants.findForUpdate(counterpartyTenantId, grantId).orElse(null);
                lockedOwn = grants.findForUpdate(tenant.value(), grantId)
                        .orElseThrow(() -> new PipelineNotFoundException("pipeline grant not found"));
            }
            PipelineGrant revokedOwn = disabled(lockedOwn, now);
            grants.update(revokedOwn);
            if (lockedCounterparty != null && lockedCounterparty.enabled()) {
                grants.update(disabled(lockedCounterparty, now));
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    REVOKE,
                    AuditTargets.PIPELINE_GRANT + grantId,
                    AuditDetails.of(
                            "grantId", grantId.toString(),
                            "counterpartyTenantId",
                                    lockedOwn.counterpartyTenantId().toString()),
                    now));
            if (lockedCounterparty != null) {
                audit.append(AuditEvent.of(
                        new TenantId(lockedCounterparty.tenantId()),
                        caller.id(),
                        REVOKE,
                        AuditTargets.PIPELINE_GRANT + grantId,
                        AuditDetails.of(
                                "grantId", grantId.toString(),
                                "counterpartyTenantId", tenant.value().toString()),
                        now));
            }
            return revokedOwn;
        });
    }

    private static PipelineGrant disabled(PipelineGrant grant, Instant now) {
        return new PipelineGrant(
                grant.id(),
                grant.tenantId(),
                grant.direction(),
                grant.counterpartyTenantId(),
                grant.upstreamDefinitionId(),
                grant.downstreamDefinitionId(),
                grant.scopes(),
                false,
                grant.expiresAt(),
                grant.createdBy(),
                grant.approvedBy(),
                grant.createdAt(),
                now);
    }

    /** Expiry is read lazily at dispatch; a grant past its expiresAt is reported, never extended. */
    private void requireCrossTenant() {
        if (!features.crossTenant()) {
            throw new PipelineGrantInvalidException("cross-tenant pipeline grants are disabled");
        }
    }

    private static String details(PipelineGrant grant) {
        return AuditDetails.of(
                "grantId", grant.id().toString(),
                "direction", grant.direction().name(),
                "counterpartyTenantId", grant.counterpartyTenantId().toString(),
                "upstreamDefinitionId", grant.upstreamDefinitionId().toString(),
                "downstreamDefinitionId", grant.downstreamDefinitionId().toString(),
                "scopes",
                        String.join(
                                ",",
                                grant.scopes().stream().map(Enum::name).sorted().toList()),
                "enabled", grant.enabled(),
                "expiresAtEpochMillis",
                        grant.expiresAt() == null ? null : grant.expiresAt().toEpochMilli());
    }

    public record GrantRequest(
            PipelineGrant.Direction direction,
            UUID counterpartyTenantId,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId,
            Set<PipelineGrant.Scope> scopes,
            Boolean enabled,
            Long expiresAtEpochMillis) {}
}
