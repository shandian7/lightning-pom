package com.lightningpom.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineTemplateShare;
import com.lightningpom.core.pipeline.PipelineTemplateShare.Scope;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore.Direction;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore.State;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ManagePipelineTemplateSharesUseCase;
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
 * Cross-tenant template shares (§17.10.4): the owner files one, the recipient approves it, and either
 * side may revoke. The view never carries the template body — that only leaves through the portable
 * projection on {@code GET /pipeline-templates/{id}}.
 */
@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineTemplateShareController {

    private final ManagePipelineTemplateSharesUseCase shares;
    private final Clock clock;

    public PipelineTemplateShareController(ManagePipelineTemplateSharesUseCase shares, Clock clock) {
        this.shares = shares;
        this.clock = clock;
    }

    @PostMapping("/pipeline-templates/{templateId}/shares")
    public ResponseEntity<TemplateShareView> create(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String templateId,
            @RequestBody SaveTemplateShare body) {
        PipelineTemplateShare created = shares.create(
                caller,
                caller.tenant(),
                Uuids.repository(templateId),
                body == null || body.granteeTenantId() == null ? null : UUID.fromString(body.granteeTenantId()),
                body == null ? null : body.scopes(),
                body == null ? null : body.expiresAtEpochMillis(),
                clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipeline-template-shares/" + created.id()))
                .body(view(created));
    }

    @GetMapping("/pipeline-template-shares")
    public PageResult<TemplateShareView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "direction", required = false) Direction direction,
            @RequestParam(name = "state", required = false) State state,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return shares.list(caller, caller.tenant(), direction, state, PageRequest.of(current, size), clock.instant())
                .map(PipelineTemplateShareController::view);
    }

    @PostMapping("/pipeline-template-shares/{shareId}/approve")
    public TemplateShareView approve(@AuthenticationPrincipal Principal caller, @PathVariable String shareId) {
        return view(shares.approve(caller, caller.tenant(), Uuids.repository(shareId), clock.instant()));
    }

    @PostMapping("/pipeline-template-shares/{shareId}/revoke")
    public TemplateShareView revoke(@AuthenticationPrincipal Principal caller, @PathVariable String shareId) {
        return view(shares.revoke(caller, caller.tenant(), Uuids.repository(shareId), clock.instant()));
    }

    private static TemplateShareView view(PipelineTemplateShare share) {
        return new TemplateShareView(
                share.id(),
                share.tenantId(),
                share.templateId(),
                share.granteeTenantId(),
                share.scopes(),
                share.enabled(),
                share.approved(),
                share.expiresAt() == null ? null : share.expiresAt().toEpochMilli(),
                share.createdAt().toEpochMilli(),
                share.updatedAt().toEpochMilli());
    }

    public record SaveTemplateShare(String granteeTenantId, Set<Scope> scopes, Long expiresAtEpochMillis) {}

    public record TemplateShareView(
            UUID id,
            UUID tenantId,
            UUID templateId,
            UUID granteeTenantId,
            Set<Scope> scopes,
            boolean enabled,
            boolean approved,
            Long expiresAtEpochMillis,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {}
}
