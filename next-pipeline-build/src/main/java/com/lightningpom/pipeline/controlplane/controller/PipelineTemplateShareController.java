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
import com.lightningpom.core.pipeline.PipelineTemplateShare;
import com.lightningpom.core.pipeline.PipelineTemplateShare.Scope;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore.Direction;
import com.lightningpom.core.pipeline.PipelineTemplateShareStore.State;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplate;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateStore;
import com.lightningpom.pipeline.core.usecase.ManagePipelineTemplateSharesUseCase;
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
    private final PipelineTemplateStore templates;
    private final TenantStore tenants;
    private final Clock clock;

    public PipelineTemplateShareController(
            ManagePipelineTemplateSharesUseCase shares,
            PipelineTemplateStore templates,
            TenantStore tenants,
            Clock clock) {
        this.shares = shares;
        this.templates = templates;
        this.tenants = tenants;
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
                .map(this::view);
    }

    @PostMapping("/pipeline-template-shares/{shareId}/approve")
    public TemplateShareView approve(@AuthenticationPrincipal Principal caller, @PathVariable String shareId) {
        PipelineTemplateShare approved =
                shares.approve(caller, caller.tenant(), Uuids.repository(shareId), clock.instant());
        return view(approved);
    }

    @PostMapping("/pipeline-template-shares/{shareId}/revoke")
    public TemplateShareView revoke(@AuthenticationPrincipal Principal caller, @PathVariable String shareId) {
        PipelineTemplateShare revoked =
                shares.revoke(caller, caller.tenant(), Uuids.repository(shareId), clock.instant());
        return view(revoked);
    }

    /** The shared template's own name, read from the owning tenant; null when no row answers. */
    private String templateName(PipelineTemplateShare share) {
        return templates
                .find(share.tenantId(), share.templateId())
                .map(PipelineTemplate::name)
                .orElse(null);
    }

    /** The owning tenant's registry name, for a share this tenant received. */
    private String tenantName(PipelineTemplateShare share) {
        return tenants.displayNameOf(new TenantId(share.tenantId())).orElse(null);
    }

    /** The recipient tenant's registry name; the grantee id stays on the row either way. */
    private String granteeTenantName(PipelineTemplateShare share) {
        if (share.granteeTenantId() == null) {
            return null;
        }
        return tenants.displayNameOf(new TenantId(share.granteeTenantId())).orElse(null);
    }

    private TemplateShareView view(PipelineTemplateShare share) {
        return new TemplateShareView(
                share.id(),
                share.tenantId(),
                tenantName(share),
                share.templateId(),
                templateName(share),
                share.granteeTenantId(),
                granteeTenantName(share),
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
            /** The owning tenant's registry name; null when no row answers. */
            String tenantName,
            UUID templateId,
            /** Readable name of the shared template; null when the owner has no row this store can read. */
            String templateName,
            UUID granteeTenantId,
            /** The recipient tenant's registry name; null when no row answers, and the id stays readable. */
            String granteeTenantName,
            Set<Scope> scopes,
            boolean enabled,
            boolean approved,
            Long expiresAtEpochMillis,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {}
}
