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
package com.lightningpom.identity.controlplane.controller;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.invite.CrossTenantInvite.InviteType;
import com.lightningpom.core.invite.CrossTenantInvite.OfferedSide;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.core.usecase.ManageCrossTenantInvitesUseCase;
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
 * Cross-tenant invite codes (Phase 5): an OWNER offers a resource they own, the receiving tenant previews
 * the readable name and redeems the code against one of its own resources. The preview view deliberately
 * carries no issuer tenant id and no resource id - the code is the only thing that names the offer.
 */
@RestController
@RequestMapping("/api/v1/cross-tenant-invites")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class CrossTenantInviteController {

    private final ManageCrossTenantInvitesUseCase invites;
    private final TenantStore tenants;
    private final Clock clock;

    public CrossTenantInviteController(ManageCrossTenantInvitesUseCase invites, TenantStore tenants, Clock clock) {
        this.invites = invites;
        this.tenants = tenants;
        this.clock = clock;
    }

    @PostMapping
    public ResponseEntity<InviteCreatedView> create(
            @AuthenticationPrincipal Principal caller, @RequestBody(required = false) SaveInvite body) {
        ManageCrossTenantInvitesUseCase.CreatedInvite created = invites.create(
                caller,
                caller.tenant(),
                new ManageCrossTenantInvitesUseCase.CreateRequest(
                        inviteType(body),
                        uuid(body == null ? null : body.resourceId(), "resourceId"),
                        offeredSide(body),
                        body == null ? null : body.maxUses(),
                        body == null ? null : body.expiresAtEpochMillis()),
                clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/cross-tenant-invites/" + created.id()))
                .body(new InviteCreatedView(
                        created.id(), created.token(), created.expiresAt().toEpochMilli()));
    }

    @PostMapping("/preview")
    public InvitePreviewView preview(
            @AuthenticationPrincipal Principal caller, @RequestBody(required = false) PreviewRequest body) {
        ManageCrossTenantInvitesUseCase.InvitePreview preview =
                invites.preview(caller, body == null ? null : body.token(), clock.instant());
        return new InvitePreviewView(
                preview.inviteType(),
                tenantName(preview.issuerTenantId()),
                preview.remoteResourceName(),
                preview.remoteSide(),
                preview.expiresAtEpochMillis());
    }

    @PostMapping("/redeem")
    public RedeemedInviteView redeem(
            @AuthenticationPrincipal Principal caller, @RequestBody(required = false) RedeemRequest body) {
        ManageCrossTenantInvitesUseCase.RedeemedInvite redeemed = invites.redeem(
                caller,
                caller.tenant(),
                body == null ? null : body.token(),
                uuid(body == null ? null : body.localDefinitionId(), "localDefinitionId"),
                clock.instant());
        return new RedeemedInviteView(
                redeemed.kind(),
                redeemed.grantId(),
                redeemed.shareId(),
                redeemed.counterpartyTenantId(),
                tenantName(redeemed.counterpartyTenantId()));
    }

    /** The codes this tenant minted: what is still waiting, what was spent or withdrew. */
    @GetMapping("/mine")
    public PageResult<IssuedInviteView> mine(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return invites.mine(caller, caller.tenant(), PageRequest.of(current, size), clock.instant())
                .map(CrossTenantInviteController::view);
    }

    @PostMapping("/{id}/revoke")
    public ResponseEntity<Void> revoke(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        invites.revoke(caller, caller.tenant(), uuid(id, "id"), clock.instant());
        return ResponseEntity.noContent().build();
    }

    private static IssuedInviteView view(ManageCrossTenantInvitesUseCase.IssuedInvite invite) {
        return new IssuedInviteView(
                invite.id(),
                invite.inviteType(),
                invite.offeredSide(),
                invite.state(),
                invite.maxUses(),
                invite.usedCount(),
                invite.expiresAtEpochMillis(),
                invite.createdAtEpochMillis());
    }

    private String tenantName(UUID tenantId) {
        return tenants.displayNameOf(new TenantId(tenantId)).orElse(null);
    }

    private static InviteType inviteType(SaveInvite body) {
        if (body == null || body.inviteType() == null) {
            return null;
        }
        return parse(body.inviteType(), "inviteType", InviteType.values());
    }

    private static OfferedSide offeredSide(SaveInvite body) {
        if (body == null || body.offeredSide() == null) {
            return null;
        }
        return parse(body.offeredSide(), "offeredSide", OfferedSide.values());
    }

    private static <E extends Enum<E>> E parse(String text, String field, E[] values) {
        for (E value : values) {
            if (value.name().equals(text)) {
                return value;
            }
        }
        StringBuilder allowed = new StringBuilder();
        for (E value : values) {
            if (!allowed.isEmpty()) {
                allowed.append(" or ");
            }
            allowed.append(value.name());
        }
        throw new IllegalArgumentException(field + " must be " + allowed);
    }

    private static UUID uuid(String text, String field) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException malformed) {
            throw new IllegalArgumentException(field + " has to be a UUID");
        }
    }

    public record SaveInvite(
            String inviteType, String resourceId, String offeredSide, Integer maxUses, Long expiresAtEpochMillis) {}

    public record PreviewRequest(String token) {}

    /**
     * The issuer's own roster. No plaintext: it was shown once and never stored, so a code lost here cannot
     * be recovered - only retired or waited out.
     */
    public record IssuedInviteView(
            UUID id,
            InviteType inviteType,
            OfferedSide offeredSide,
            String state,
            int maxUses,
            int usedCount,
            long expiresAtEpochMillis,
            long createdAtEpochMillis) {}

    public record RedeemRequest(String token, String localDefinitionId) {}

    /** The plaintext code appears here exactly once, on the answer that issued it. */
    public record InviteCreatedView(UUID id, String token, long expiresAtEpochMillis) {}

    /**
     * Deliberately no issuer tenant id and no resource id: an operator can recognise the offer without the
     * response becoming a lookup by the other tenant's internals.
     */
    public record InvitePreviewView(
            InviteType inviteType,
            String issuerTenantName,
            String remoteResourceName,
            OfferedSide remoteSide,
            long expiresAtEpochMillis) {}

    public record RedeemedInviteView(
            InviteType kind, UUID grantId, UUID shareId, UUID counterpartyTenantId, String counterpartyTenantName) {}
}
