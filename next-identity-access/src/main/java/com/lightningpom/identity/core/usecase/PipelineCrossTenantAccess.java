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
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineGrantValidator;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.identity.client.PipelineCrossTenantLinkClient;
import com.lightningpom.identity.client.PipelineCrossTenantLinkSummary;
import com.lightningpom.identity.client.PipelineRunClient;
import com.lightningpom.identity.client.PipelineRunSummary;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Cross-tenant read authorization and child-link access checks for the pipeline run reader.
 *
 * <p>The runs, the grants and the cross-tenant links belong to the pipeline-build service, so this class
 * asks that service for them through the two ports it publishes rather than importing its rows. The
 * authorization arithmetic itself stays here, because it is the identity service's own policy: which grant
 * halves have to line up before one tenant may read another's run.
 */
final class PipelineCrossTenantAccess {

    /** The audit verb a cross-tenant read is booked under. */
    private static final String GRANT_READ = "pipeline.grant.read";

    private final PipelineRunClient runs;
    private final PipelineGrantStore grants;
    private final PipelineCrossTenantLinkClient crossTenantRuns;
    private final PipelineFeatures features;
    private final AuditRecorder audit;
    private final Clock clock;
    private final UnitOfWork unitOfWork;

    PipelineCrossTenantAccess(
            PipelineRunClient runs,
            PipelineGrantStore grants,
            PipelineCrossTenantLinkClient crossTenantRuns,
            PipelineFeatures features,
            AuditRecorder audit,
            Clock clock,
            UnitOfWork unitOfWork) {
        this.runs = runs;
        this.grants = grants;
        this.crossTenantRuns = crossTenantRuns;
        this.features = features;
        this.audit = audit;
        this.clock = clock;
        this.unitOfWork = unitOfWork;
    }

    List<ChildLinkAccess> crossTenantChildren(Principal caller, TenantId tenant, UUID parentRunId) {
        RoleBasedAuthorizer.require(caller, Action.READ_PIPELINE_DETAILS, tenant);
        runs.findRun(tenant.value(), parentRunId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline run " + parentRunId + " not found"));
        if (crossTenantRuns == null) {
            return List.of();
        }
        List<PipelineCrossTenantLinkSummary> links = crossTenantRuns.linksByParent(tenant.value(), parentRunId);
        if (grants == null || !features.crossTenant()) {
            return links.stream()
                    .map(link -> new ChildLinkAccess(link.parentStageRunId(), null, null, null, false, link.state()))
                    .toList();
        }
        Map<UUID, PipelineGrant> outbound = new HashMap<>();
        Map<UUID, PipelineGrant> inbound = new HashMap<>();
        List<ChildLinkAccess> access = new ArrayList<>(links.size());
        for (PipelineCrossTenantLinkSummary link : links) {
            PipelineGrant upstream = outbound.computeIfAbsent(
                    link.grantId(), id -> grants.find(link.parentTenantId(), id).orElse(null));
            PipelineGrant downstream = inbound.computeIfAbsent(
                    link.grantId(), id -> grants.find(link.childTenantId(), id).orElse(null));
            boolean readable = childReadBlocker(caller, link, upstream, downstream, PipelineGrant.Scope.READ_STATUS)
                    .isEmpty();
            access.add(new ChildLinkAccess(
                    link.parentStageRunId(),
                    readable ? link.childTenantId() : null,
                    readable ? link.childRunId() : null,
                    readable ? link.childDefinitionId() : null,
                    readable,
                    link.state()));
        }
        return List.copyOf(access);
    }

    boolean hasCrossTenantScope(Principal caller, PipelineRunSummary run, PipelineGrant.Scope scope) {
        try {
            authorizeCrossTenant(caller, run, scope);
            return true;
        } catch (PipelineNotFoundException notFound) {
            return false;
        }
    }

    PipelineGrant authorizeCrossTenant(Principal caller, PipelineRunSummary run, PipelineGrant.Scope required) {
        if (grants == null || !features.crossTenant()) {
            throw new PipelineNotFoundException("pipeline run " + run.id() + " not found");
        }
        for (PipelineGrant outbound :
                grants.findByUpstream(run.tenantId(), caller.tenant().value(), run.definitionId())) {
            PipelineGrant inbound =
                    grants.find(caller.tenant().value(), outbound.id()).orElse(null);
            if (!validReadGrant(outbound, inbound, caller.tenant().value(), run, required)) {
                continue;
            }
            if (audit != null) {
                AuditEvent event = AuditEvent.of(
                        caller.tenant(),
                        caller.id(),
                        GRANT_READ,
                        AuditTargets.PIPELINE_GRANT + outbound.id(),
                        AuditDetails.of(
                                "grantId", outbound.id().toString(),
                                "runId", run.id().toString(),
                                "kind", required.name(),
                                "outcome", "read"),
                        clock.instant());
                unitOfWork.run(() -> audit.append(event));
            }
            return outbound;
        }
        throw new PipelineNotFoundException("pipeline run " + run.id() + " not found");
    }

    boolean validReadGrant(
            PipelineGrant outbound,
            PipelineGrant inbound,
            UUID recipientTenant,
            PipelineRunSummary run,
            PipelineGrant.Scope required) {
        return outbound != null
                && inbound != null
                && outbound.direction() == PipelineGrant.Direction.OUTBOUND
                && inbound.direction() == PipelineGrant.Direction.INBOUND
                && outbound.tenantId().equals(run.tenantId())
                && outbound.counterpartyTenantId().equals(recipientTenant)
                && inbound.tenantId().equals(recipientTenant)
                && inbound.counterpartyTenantId().equals(run.tenantId())
                && outbound.upstreamDefinitionId().equals(run.definitionId())
                && inbound.upstreamDefinitionId().equals(run.definitionId())
                && outbound.downstreamDefinitionId().equals(inbound.downstreamDefinitionId())
                && outbound.approvedBy() != null
                && inbound.approvedBy() != null
                && outbound.enabled()
                && inbound.enabled()
                && !outbound.expiredAt(clock.instant())
                && !inbound.expiredAt(clock.instant())
                && outbound.scopes().contains(required)
                && inbound.scopes().contains(required);
    }

    PipelineCrossTenantLinkSummary childLink(Principal caller, PipelineRunSummary run) {
        if (crossTenantRuns == null || grants == null || !features.crossTenant()) {
            return null;
        }
        return crossTenantRuns
                .findLinkByChild(run.tenantId(), run.id())
                .filter(link -> link.parentTenantId().equals(caller.tenant().value()))
                .orElse(null);
    }

    PipelineGrant authorizeChildGrant(
            Principal caller, PipelineCrossTenantLinkSummary link, PipelineGrant.Scope required) {
        PipelineGrant outbound =
                grants.find(link.parentTenantId(), link.grantId()).orElse(null);
        PipelineGrant inbound =
                grants.find(link.childTenantId(), link.grantId()).orElse(null);
        if (childReadBlocker(caller, link, outbound, inbound, required).isPresent()) {
            throw new PipelineNotFoundException("pipeline run " + link.childRunId() + " not found");
        }
        auditChildGrantRead(caller, link, required);
        return outbound;
    }

    boolean childGrantAllows(Principal caller, PipelineCrossTenantLinkSummary link, PipelineGrant.Scope required) {
        PipelineGrant outbound =
                grants.find(link.parentTenantId(), link.grantId()).orElse(null);
        PipelineGrant inbound =
                grants.find(link.childTenantId(), link.grantId()).orElse(null);
        boolean allowed =
                childReadBlocker(caller, link, outbound, inbound, required).isEmpty();
        if (allowed) {
            auditChildGrantRead(caller, link, required);
        }
        return allowed;
    }

    void auditChildGrantRead(Principal caller, PipelineCrossTenantLinkSummary link, PipelineGrant.Scope required) {
        if (audit == null) {
            return;
        }
        AuditEvent event = AuditEvent.of(
                caller.tenant(),
                caller.id(),
                GRANT_READ,
                AuditTargets.PIPELINE_GRANT + link.grantId(),
                AuditDetails.of(
                        "grantId", link.grantId().toString(),
                        "runId", link.childRunId().toString(),
                        "kind", required.name(),
                        "outcome", "read"),
                clock.instant());
        unitOfWork.run(() -> audit.append(event));
    }

    Optional<String> childReadBlocker(
            Principal caller,
            PipelineCrossTenantLinkSummary link,
            PipelineGrant outbound,
            PipelineGrant inbound,
            PipelineGrant.Scope required) {
        return PipelineGrantValidator.childReadBlocker(
                outbound,
                inbound,
                caller.tenant().value(),
                link.parentDefinitionId(),
                link.childDefinitionId(),
                required,
                clock.instant());
    }
}
