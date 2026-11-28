package com.lightningpom.controlplane.controller;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ManagePipelineGrantsUseCase;
import java.net.URI;
import java.time.Clock;
import java.util.Set;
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
    private final Clock clock;

    public PipelineGrantController(ManagePipelineGrantsUseCase grants, Clock clock) {
        this.grants = grants;
        this.clock = clock;
    }

    @GetMapping("/pipeline-grants")
    public PageResult<GrantView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "direction", required = false) PipelineGrant.Direction direction,
            @RequestParam(name = "counterpartyTenantId", required = false) String counterpartyTenantId,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return grants
                .list(
                        caller,
                        caller.tenant(),
                        direction,
                        counterpartyTenantId == null ? null : UUID.fromString(counterpartyTenantId),
                        PageRequest.of(current, size))
                .map(PipelineGrantController::view);
    }

    @PostMapping("/pipeline-grants")
    public ResponseEntity<GrantView> create(
            @AuthenticationPrincipal Principal caller, @RequestBody SaveGrant body) {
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

    private static GrantView view(PipelineGrant grant) {
        return new GrantView(
                grant.id(),
                grant.tenantId(),
                grant.direction(),
                grant.counterpartyTenantId(),
                grant.upstreamDefinitionId(),
                grant.downstreamDefinitionId(),
                grant.scopes(),
                grant.enabled(),
                grant.approvedBy() != null,
                grant.expiresAt() == null ? null : grant.expiresAt().toEpochMilli(),
                grant.createdAt().toEpochMilli(),
                grant.updatedAt().toEpochMilli());
    }

    public record SaveGrant(
            PipelineGrant.Direction direction,
            String counterpartyTenantId,
            String upstreamDefinitionId,
            String downstreamDefinitionId,
            Set<PipelineGrant.Scope> scopes,
            Boolean enabled,
            Long expiresAtEpochMillis) {}

    /**
     * The tenant id columns are the caller's own mirror row; the counterparty stays opaque — an id, a
     * direction and whether the authorization has been approved, never the other tenant's names.
     */
    public record GrantView(
            UUID id,
            UUID tenantId,
            PipelineGrant.Direction direction,
            UUID counterpartyTenantId,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId,
            Set<PipelineGrant.Scope> scopes,
            boolean enabled,
            boolean approved,
            Long expiresAtEpochMillis,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {}
}
