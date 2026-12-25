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
import com.lightningpom.core.invite.CrossTenantInvite;
import com.lightningpom.core.invite.CrossTenantInvite.InviteType;
import com.lightningpom.core.invite.CrossTenantInvite.OfferedSide;
import com.lightningpom.core.invite.CrossTenantInviteStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineHookRateLimitException;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineTemplateShare;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.saga.SagaCoordinator;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.identity.client.PipelineClient;
import com.lightningpom.identity.client.PipelineDefinitionSummary;
import com.lightningpom.identity.client.PipelineShareClient;
import com.lightningpom.identity.client.PipelineTemplateSummary;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Cross-tenant invite codes (Phase 5). An OWNER of the issuing tenant offers a resource they own - one of
 * their pipeline definitions for a grant, or one of their templates for a share - and the receiving tenant
 * pastes the code, previews the readable name, then redeems it against a resource of their own. The code
 * replaces blind-typing a counterparty UUID: the only cross-tenant read is driven by an existing token, and
 * preview never carries the issuer's tenant id or resource id.
 *
 * <p>Redemption reuses the grant/share domain rather than inventing a third shape: a grant invite mints the
 * recipient's half of a {@link PipelineGrant} through the pipeline-build service (direction and owned side
 * derived from the offered side, approval still pending), and a template-share invite files a
 * {@link PipelineTemplateShare} in the issuer's tenant with {@code approved = false}.
 *
 * <p>The definitions and the templates themselves live in the pipeline-build service, so this use case asks
 * that service what it owns rather than reaching into its rows: {@link PipelineClient} is the boundary, and
 * the portability rules and the serialized size stay where the stage shapes are.
 */
public final class ManageCrossTenantInvitesUseCase {

    public static final Action ACTION = Action.MANAGE_PIPELINE_GRANTS;

    /** A code is a bearer credential; one day keeps the window an operator has to notice a leak small. */
    public static final Duration DEFAULT_TTL = Duration.ofHours(24);

    /**
     * Rate limits are in-memory fixed windows, one per user per tenant, counted on this instance. That is
     * deliberately weaker than a shared counter: a cluster should front this route with gateway rate
     * limiting before relying on it, and the contract asks for memory counting rather than a distributed
     * dependency. Ten a minute leaves room for a paste-and-retry loop while making a guessing client's
     * throughput negligible next to the 256-bit code space.
     */
    private static final int MAX_ATTEMPTS_PER_MINUTE = 10;
    /** The roster is a status list, not an archive: a page far larger than this only serves a scrape. */
    private static final int MAX_ROSTER_ROWS_PER_PAGE = 200;

    private static final long RATE_WINDOW_MILLIS = 60_000;

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();

    private final CrossTenantInviteStore invites;
    private final PipelineClient pipelines;
    private final PipelineShareClient shares;
    private final PipelineFeatures features;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    private final Map<String, Window> previewTries = new ConcurrentHashMap<>();
    private final Map<String, Window> redeemTries = new ConcurrentHashMap<>();
    private final CrossTenantRedemption redemption;

    public ManageCrossTenantInvitesUseCase(
            CrossTenantInviteStore invites,
            PipelineClient pipelines,
            PipelineShareClient shares,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SagaCoordinator saga) {
        this.invites = invites;
        this.pipelines = pipelines;
        this.shares = shares;
        this.features = features;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.redemption = new CrossTenantRedemption(invites, pipelines, shares, audit, unitOfWork, saga);
    }

    /** Issues one code. The plaintext is returned once and only its SHA-256 hex reaches the store. */
    public CreatedInvite create(Principal caller, TenantId tenant, CreateRequest request, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        CrossTenantRedemption.requireCrossTenant(features);
        CreateRequest body = Objects.requireNonNull(request, "request");
        if (body.inviteType() == null) {
            throw new IllegalArgumentException("inviteType is required");
        }
        if (body.resourceId() == null) {
            throw new IllegalArgumentException("resourceId is required");
        }
        int maxUses = body.maxUses() == null ? 1 : body.maxUses();
        if (maxUses < 1) {
            throw new IllegalArgumentException("maxUses must be at least 1");
        }
        Instant expiresAt = body.expiresAtEpochMillis() == null
                ? now.plus(DEFAULT_TTL)
                : Instant.ofEpochMilli(body.expiresAtEpochMillis());
        if (!expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("expiresAt must be in the future");
        }
        // The offered resource has to be the issuer's own; an invite can only ever carry a resource the
        // issuer could legitimately name, and the recipient validates its own side at redemption.
        if (body.inviteType() == InviteType.GRANT) {
            if (body.offeredSide() == null) {
                throw new IllegalArgumentException("offeredSide is required for a grant invite");
            }
            PipelineDefinitionSummary own = pipelines
                    .findDefinition(tenant.value(), body.resourceId())
                    .orElseThrow(() ->
                            new IllegalArgumentException("the offered definition does not belong to this tenant"));
            if (!own.enabled()) {
                throw new IllegalArgumentException("the offered definition is disabled");
            }
        } else {
            if (body.offeredSide() != null) {
                throw new IllegalArgumentException("offeredSide does not apply to a template share invite");
            }
            PipelineTemplateSummary template = pipelines
                    .findTemplate(tenant.value(), body.resourceId())
                    .orElseThrow(
                            () -> new IllegalArgumentException("the offered template does not belong to this tenant"));
            pipelines.requirePortableTemplate(tenant.value(), template.id());
            requireWithinSize(tenant, template.id());
        }
        String token = newToken(body.inviteType());
        CrossTenantInvite invite = new CrossTenantInvite(
                UUID.randomUUID(),
                sha256Hex(token),
                body.inviteType(),
                tenant.value(),
                caller.id(),
                body.resourceId(),
                body.offeredSide(),
                maxUses,
                0,
                expiresAt,
                null,
                now);
        unitOfWork.run(() -> {
            invites.create(invite);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    body.inviteType() == InviteType.GRANT
                            ? CrossTenantRedemption.GRANT_CREATE
                            : CrossTenantRedemption.TEMPLATE_SHARE,
                    CrossTenantRedemption.inviteTarget(invite),
                    AuditDetails.of(
                            body.inviteType() == InviteType.GRANT ? "definitionId" : "templateId",
                            invite.resourceId().toString(),
                            "issuerUserId",
                            caller.id(),
                            "expiresAtEpochMillis",
                            expiresAt.toEpochMilli()),
                    now));
            return null;
        });
        return new CreatedInvite(invite.id(), token, expiresAt);
    }

    /**
     * The masked preview. It resolves the issuer's display name and the offered resource's name, and stops
     * there: the issuer's tenant id and resource id never leave this method, let alone the HTTP view.
     */
    public InvitePreview preview(Principal caller, String token, Instant now) {
        // Same door as the other three: only an owner of a tenant stands to accept an offer, and the whole
        // mechanism is off unless the deployment enabled cross-tenant work.
        RoleBasedAuthorizer.require(caller, ACTION, caller.tenant());
        CrossTenantRedemption.requireCrossTenant(features);
        allow(previewTries, caller, "preview");
        CrossTenantInvite invite = requireUsable(token, now);
        String remoteName;
        if (invite.inviteType() == InviteType.GRANT) {
            remoteName = pipelines
                    .findDefinition(invite.issuerTenantId(), invite.resourceId())
                    .map(PipelineDefinitionSummary::name)
                    .orElse(null);
        } else {
            remoteName = pipelines
                    .findTemplate(invite.issuerTenantId(), invite.resourceId())
                    .map(PipelineTemplateSummary::name)
                    .orElse(null);
        }
        return new InvitePreview(
                invite.inviteType(),
                invite.issuerTenantId(),
                remoteName,
                invite.offeredSide(),
                invite.expiresAt().toEpochMilli());
    }

    /** Consumes one use atomically, then files the received grant or share. */
    public RedeemedInvite redeem(Principal caller, TenantId tenant, String token, UUID localDefinitionId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        CrossTenantRedemption.requireCrossTenant(features);
        allow(redeemTries, caller, "redeem");
        CrossTenantInvite invite = requireUsable(token, now);
        if (invite.issuerTenantId().equals(tenant.value())) {
            // A code is a capability for another tenant; letting the issuer redeem it would create a
            // within-tenant grant/share that the domain records refuse anyway.
            throw new IllegalArgumentException("an invite code cannot be redeemed inside the issuing tenant");
        }
        return switch (invite.inviteType()) {
            case GRANT -> redemption.redeemGrant(caller, tenant, invite, localDefinitionId, now);
            case TEMPLATE_SHARE -> redemption.redeemShare(caller, tenant, invite, now);
        };
    }

    /**
     * The codes this tenant has minted, newest first. Only state and counters come back: the plaintext was
     * shown once at creation and never stored, so the roster cannot resurrect a lost code - it can only say
     * what is still waiting.
     */
    public PageResult<IssuedInvite> mine(Principal caller, TenantId tenant, PageRequest page, Instant now) {
        // Only ownership is required here: with cross-tenant work switched off nothing can be minted, so an
        // empty roster is the truthful answer rather than a refusal. Reading your own rows is not itself a
        // cross-tenant read.
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        int size = Math.max(1, Math.min(page.size(), MAX_ROSTER_ROWS_PER_PAGE));
        PageRequest bounded = PageRequest.of(page.current(), size);
        return PageResult.of(
                invites.listByIssuer(tenant.value(), size, bounded.offset()).stream()
                        .map(invite -> IssuedInvite.of(invite, now))
                        .toList(),
                invites.countByIssuer(tenant.value()),
                bounded);
    }

    /** Revocation is idempotent and scoped to the issuer by the conditional update itself. */
    public void revoke(Principal caller, TenantId tenant, UUID inviteId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        invites.revoke(inviteId, tenant.value(), now);
    }

    private CrossTenantInvite requireUsable(String token, Instant now) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("an invite code is required");
        }
        CrossTenantInvite invite = invites.findByTokenHash(sha256Hex(token.trim()))
                .orElseThrow(() -> new IllegalArgumentException("this invite code is unknown"));
        if (invite.revokedAt() != null) {
            throw new IllegalArgumentException("this invite code has been revoked");
        }
        if (!now.isBefore(invite.expiresAt())) {
            throw new IllegalArgumentException("this invite code has expired");
        }
        if (invite.usedCount() >= invite.maxUses()) {
            throw new IllegalArgumentException("this invite code has no uses left");
        }
        return invite;
    }

    /**
     * The portable size ceiling. The serialization is the owning service's - it knows the stage shapes - so
     * the size is asked for rather than re-derived here.
     */
    private void requireWithinSize(TenantId tenant, UUID templateId) {
        int bytes = pipelines.portableTemplateSizeBytes(tenant.value(), templateId);
        if (bytes > 4 * 1024 * 1024) {
            throw new PipelineLimitExceededException("portable template exceeds 4 MiB");
        }
    }

    private static String newToken(InviteType type) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String prefix = type == InviteType.GRANT ? "pgi_" : "tsi_";
        return prefix + BASE64_URL.encodeToString(bytes);
    }

    private static String sha256Hex(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of()
                    .formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)))
                    .toLowerCase(Locale.ROOT);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    /**
     * Fixed-window counting, keyed by tenant and user. The window object is mutated only under its own
     * monitor, so a burst from one account serialises while different accounts never contend.
     */
    private void allow(Map<String, Window> attempts, Principal caller, String what) {
        String key = caller.tenant().value() + ":" + caller.id();
        Window window = attempts.computeIfAbsent(key, _ -> new Window());
        long now = System.currentTimeMillis();
        synchronized (window) {
            if (now - window.startedAt >= RATE_WINDOW_MILLIS) {
                window.startedAt = now;
                window.count = 0;
            }
            if (window.count >= MAX_ATTEMPTS_PER_MINUTE) {
                // The one reused rate-limit refusal: 429 without adding an error code to the contract.
                throw new PipelineHookRateLimitException(
                        "too many invite-code " + what + " attempts; try again in a minute");
            }
            window.count++;
        }
    }

    private static final class Window {
        private long startedAt = System.currentTimeMillis();
        private int count;
    }

    public record CreateRequest(
            InviteType inviteType,
            UUID resourceId,
            OfferedSide offeredSide,
            Integer maxUses,
            Long expiresAtEpochMillis) {}

    /** The plaintext token is in this record and nowhere else; it is serialized once, on the creation response. */
    public record CreatedInvite(UUID id, String token, Instant expiresAt) {}

    /** One row of the issuer's roster; the state is derived so an expired code is never called spent. */
    public record IssuedInvite(
            UUID id,
            InviteType inviteType,
            OfferedSide offeredSide,
            String state,
            int maxUses,
            int usedCount,
            long expiresAtEpochMillis,
            long createdAtEpochMillis) {

        static IssuedInvite of(CrossTenantInvite invite, Instant now) {
            String state;
            if (invite.revokedAt() != null) {
                state = "REVOKED";
            } else if (invite.usedCount() >= invite.maxUses()) {
                state = "REDEEMED";
            } else if (!invite.expiresAt().isAfter(now)) {
                state = "EXPIRED";
            } else {
                state = "PENDING";
            }
            return new IssuedInvite(
                    invite.id(),
                    invite.inviteType(),
                    invite.offeredSide(),
                    state,
                    invite.maxUses(),
                    invite.usedCount(),
                    invite.expiresAt().toEpochMilli(),
                    invite.createdAt().toEpochMilli());
        }
    }

    public record InvitePreview(
            InviteType inviteType,
            UUID issuerTenantId,
            String remoteResourceName,
            OfferedSide remoteSide,
            long expiresAtEpochMillis) {}

    public record RedeemedInvite(InviteType kind, UUID grantId, UUID shareId, UUID counterpartyTenantId) {}
}
