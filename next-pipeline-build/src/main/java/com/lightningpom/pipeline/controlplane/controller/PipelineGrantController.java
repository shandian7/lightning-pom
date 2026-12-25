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
package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.usecase.ManagePipelineGrantsUseCase;
import java.net.URI;
import java.time.Clock;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Cross-tenant pipeline grants (§17.10.3): each tenant only ever sees its own mirror row, approvals
 * are filed by the counterparty, and a revoke stops future triggers on both sides.
 */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineGrantController {

    private final ManagePipelineGrantsUseCase grants;
    private final PipelineDefinitionQueries definitions;
    private final TenantStore tenants;
    private final Clock clock;

    public PipelineGrantController(
            ManagePipelineGrantsUseCase grants,
            PipelineDefinitionQueries definitions,
            TenantStore tenants,
            Clock clock) {
        this.grants = grants;
        this.definitions = definitions;
        this.tenants = tenants;
        this.clock = clock;
    }

    @GetMapping("/pipeline-grants")
    public PageResult<GrantView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "direction", required = false) PipelineGrant.Direction direction,
            @RequestParam(name = "counterpartyTenantId", required = false) String counterpartyTenantId,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return grants.list(
                        caller,
                        caller.tenant(),
                        direction,
                        counterpartyTenantId == null ? null : UUID.fromString(counterpartyTenantId),
                        PageRequest.of(current, size))
                .map(this::view);
    }

    @PostMapping("/pipeline-grants")
    public ResponseEntity<GrantView> create(@AuthenticationPrincipal Principal caller, @RequestBody SaveGrant body) {
        PipelineGrant created = grants.create(caller, caller.tenant(), request(body), clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipeline-grants/" + created.id()))
                .body(view(created));
    }

    @PostMapping("/pipeline-grants/{grantId}/approve")
    public GrantView approve(@AuthenticationPrincipal Principal caller, @PathVariable String grantId) {
        return view(grants.approve(caller, caller.tenant(), Uuids.repository(grantId), clock.instant()));
    }

    @PostMapping("/pipeline-grants/{grantId}/revoke")
    public GrantView revoke(@AuthenticationPrincipal Principal caller, @PathVariable String grantId) {
        return view(grants.revoke(caller, caller.tenant(), Uuids.repository(grantId), clock.instant()));
    }

    private static ManagePipelineGrantsUseCase.GrantRequest request(SaveGrant body) {
        if (body == null) {
            return new ManagePipelineGrantsUseCase.GrantRequest(null, null, null, null, null, null, null);
        }
        return new ManagePipelineGrantsUseCase.GrantRequest(
                body.direction(),
                body.counterpartyTenantId() == null ? null : UUID.fromString(body.counterpartyTenantId()),
                body.upstreamDefinitionId() == null ? null : Uuids.repository(body.upstreamDefinitionId()),
                body.downstreamDefinitionId() == null ? null : Uuids.repository(body.downstreamDefinitionId()),
                body.scopes(),
                body.enabled(),
                body.expiresAtEpochMillis());
    }

    /**
     * Which side owns which definition: INBOUND means the counterparty upstream feeds our downstream, and
     * OUTBOUND mirrors it. A name is read only for a pair this grant already names - there is no route from
     * an arbitrary uuid to a remote definition, so the existing grant row is what makes the read authorized.
     */
    private String[] definitionNames(PipelineGrant grant) {
        boolean inbound = grant.direction() == PipelineGrant.Direction.INBOUND;
        UUID ownId = inbound ? grant.downstreamDefinitionId() : grant.upstreamDefinitionId();
        UUID remoteId = inbound ? grant.upstreamDefinitionId() : grant.downstreamDefinitionId();
        String own = definitions
                .findDefinition(grant.tenantId(), ownId)
                .map(PipelineDefinition::name)
                .orElse(null);
        String remote = definitions
                .findDefinition(grant.counterpartyTenantId(), remoteId)
                .map(PipelineDefinition::name)
                .orElse(null);
        return inbound ? new String[] {remote, own} : new String[] {own, remote};
    }

    /** The counterparty registry name when one answers; the id stays either way. */
    private String counterpartyName(PipelineGrant grant) {
        return tenants.displayNameOf(new TenantId(grant.counterpartyTenantId())).orElse(null);
    }

    private GrantView view(PipelineGrant grant) {
        String[] names = definitionNames(grant);
        return new GrantView(
                grant.id(),
                grant.tenantId(),
                grant.direction(),
                grant.counterpartyTenantId(),
                counterpartyName(grant),
                grant.upstreamDefinitionId(),
                names[0],
                grant.downstreamDefinitionId(),
                names[1],
                grant.scopes(),
                grant.enabled(),
                grant.approvedBy() != null,
                grant.expiresAt() == null ? null : grant.expiresAt().toEpochMilli(),
                grant.createdAt().toEpochMilli(),
                grant.updatedAt().toEpochMilli());
    }
}
