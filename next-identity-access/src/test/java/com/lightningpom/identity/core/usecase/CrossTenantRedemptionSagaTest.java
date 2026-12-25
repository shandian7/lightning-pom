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

import static com.lightningpom.core.invite.CrossTenantInvite.InviteType;
import static com.lightningpom.core.invite.CrossTenantInvite.OfferedSide;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.invite.CrossTenantInvite;
import com.lightningpom.core.invite.CrossTenantInviteStore;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineTemplateShare;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.saga.SagaCoordinator;
import com.lightningpom.core.saga.SagaStep;
import com.lightningpom.core.saga.SagaStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.identity.client.PipelineClient;
import com.lightningpom.identity.client.PipelineDefinitionSummary;
import com.lightningpom.identity.client.PipelineGrantRequest;
import com.lightningpom.identity.client.PipelineShareClient;
import com.lightningpom.identity.client.PipelineTemplateSummary;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;

/**
 * Cross-tenant invite redemption inside identity: the grant half runs as a saga whose compensating
 * action revokes the grant when the invite code cannot be consumed, and the share half files the row
 * in the issuer's tenant. The owning pipeline service is replaced by an in-memory stand-in.
 */
class CrossTenantRedemptionSagaTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-12-22T10:00:00Z");
    private static final TenantId HOME = TenantId.STANDALONE;
    private static final TenantId RECEIVER = new TenantId(UUID.randomUUID());
    private static final UUID DEFINITION = UUID.randomUUID();
    private static final UUID TEMPLATE = UUID.randomUUID();

    private final RecordingInvites invites = new RecordingInvites();
    private final RecordingPipelines pipelines = new RecordingPipelines();
    private final RecordingShares shares = new RecordingShares();
    private final RecordingAudit audit = new RecordingAudit();
    private final RecordingSaga sagaRows = new RecordingSaga();
    private final ManageCrossTenantInvitesUseCase useCase = new ManageCrossTenantInvitesUseCase(
            invites,
            pipelines,
            shares,
            new PipelineFeatures(false, false, false, false, false, false, false, false, true, true, false),
            audit,
            UnitOfWork.direct(),
            new SagaCoordinator(sagaRows, Clock.fixed(BASE_INSTANT, ZoneOffset.UTC)));

    private static Principal owner(TenantId tenant) {
        return new Principal(UUID.randomUUID().toString(), tenant, Set.of(Role.OWNER));
    }

    @Test
    void aGrantInviteIsRedeemedAfterTheOwningServiceFilesTheGrant() {
        invites.put("pgi-ok", invite("pgi-ok", InviteType.GRANT, DEFINITION, OfferedSide.UPSTREAM));

        ManageCrossTenantInvitesUseCase.RedeemedInvite redeemed =
                useCase.redeem(owner(RECEIVER), RECEIVER, "pgi-ok", UUID.randomUUID(), BASE_INSTANT);

        assertEquals(InviteType.GRANT, redeemed.kind());
        assertNotNull(redeemed.grantId());
        assertEquals(List.of(redeemed.grantId()), pipelines.created);
        assertTrue(pipelines.revoked.isEmpty(), "a consumed code needs no compensation");
        assertEquals(1, invites.redeemed);
        assertEquals(2, audit.events.size(), "both tenants keep the redemption event");
        assertEquals(List.of("DONE:pipeline-grant.create", "DONE:invite.claim"), sagaRows.states());
    }

    @Test
    void aClaimThatLosesTheRaceRevokesTheGrantFiledForIt() {
        invites.put("pgi-race", invite("pgi-race", InviteType.GRANT, DEFINITION, OfferedSide.UPSTREAM));
        invites.redeemResult = 0;

        assertThrows(
                PipelineConflictException.class,
                () -> useCase.redeem(owner(RECEIVER), RECEIVER, "pgi-race", UUID.randomUUID(), BASE_INSTANT));

        assertEquals(1, pipelines.created.size());
        assertEquals(pipelines.created, pipelines.revoked, "the grant filed for an unconsumed code is revoked");
        assertTrue(audit.events.isEmpty(), "nothing is audited for a redemption that did not happen");
        assertEquals(List.of("DONE:pipeline-grant.create", "COMPENSATED:pipeline-grant.create"), sagaRows.states());
    }

    @Test
    void aTemplateShareInviteFilesTheShareInTheIssuerTenant() {
        invites.put("tsi-ok", invite("tsi-ok", InviteType.TEMPLATE_SHARE, TEMPLATE, null));
        pipelines.templates.put(TEMPLATE, new PipelineTemplateSummary(TEMPLATE, "release template"));

        ManageCrossTenantInvitesUseCase.RedeemedInvite redeemed =
                useCase.redeem(owner(RECEIVER), RECEIVER, "tsi-ok", null, BASE_INSTANT);

        assertEquals(InviteType.TEMPLATE_SHARE, redeemed.kind());
        assertEquals(1, shares.rows.size());
        assertEquals(HOME.value(), shares.rows.getFirst().tenantId());
        assertEquals(RECEIVER.value(), shares.rows.getFirst().granteeTenantId());
        assertEquals(2, audit.events.size());
    }

    @Test
    void aTemplateThatDisappearedIsANotFound() {
        invites.put("tsi-gone", invite("tsi-gone", InviteType.TEMPLATE_SHARE, TEMPLATE, null));

        assertThrows(
                PipelineNotFoundException.class,
                () -> useCase.redeem(owner(RECEIVER), RECEIVER, "tsi-gone", null, BASE_INSTANT));
        assertTrue(shares.rows.isEmpty());
    }

    @Test
    void aTemplateAlreadySharedWithTheTenantIsAConflict() {
        invites.put("tsi-dup", invite("tsi-dup", InviteType.TEMPLATE_SHARE, TEMPLATE, null));
        invites.put("tsi-dup-2", invite("tsi-dup-2", InviteType.TEMPLATE_SHARE, TEMPLATE, null));
        pipelines.templates.put(TEMPLATE, new PipelineTemplateSummary(TEMPLATE, "release template"));
        useCase.redeem(owner(RECEIVER), RECEIVER, "tsi-dup", null, BASE_INSTANT);

        assertThrows(
                PipelineConflictException.class,
                () -> useCase.redeem(owner(RECEIVER), RECEIVER, "tsi-dup-2", null, BASE_INSTANT));
        assertEquals(1, shares.rows.size());
    }

    @Test
    void anUnknownCodeIsRefusedBeforeAnythingIsConsulted() {
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> useCase.redeem(owner(RECEIVER), RECEIVER, "pgi-nope", null, BASE_INSTANT));

        assertTrue(failure.getMessage().contains("unknown"), failure.getMessage());
        assertEquals(0, invites.redeemed);
    }

    private static CrossTenantInvite invite(String code, InviteType type, UUID resourceId, OfferedSide side) {
        return new CrossTenantInvite(
                UUID.randomUUID(),
                sha256Hex(code),
                type,
                HOME.value(),
                "owner-1",
                resourceId,
                side,
                1,
                0,
                BASE_INSTANT.plusSeconds(60),
                null,
                BASE_INSTANT);
    }

    private static String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).toLowerCase(Locale.ROOT);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static final class RecordingInvites implements CrossTenantInviteStore {

        private final Map<String, CrossTenantInvite> rows = new ConcurrentHashMap<>();
        private int redeemed;
        private int redeemResult = 1;

        void put(String code, CrossTenantInvite invite) {
            rows.put(sha256Hex(code), invite);
        }

        @Override
        public void create(CrossTenantInvite invite) {
            rows.put(invite.tokenHash(), invite);
        }

        @Override
        public Optional<CrossTenantInvite> findByTokenHash(String hash) {
            return Optional.ofNullable(rows.get(hash));
        }

        @Override
        public int redeem(UUID id, UUID redeemerTenantId, String redeemerUserId, Instant now) {
            redeemed += 1;
            return redeemResult;
        }

        @Override
        public int revoke(UUID id, UUID tenantId, Instant now) {
            return 1;
        }

        @Override
        public List<CrossTenantInvite> listByIssuer(UUID tenantId, int limit, long offset) {
            return List.of();
        }

        @Override
        public int countByIssuer(UUID tenantId) {
            return 0;
        }
    }

    private static final class RecordingPipelines implements PipelineClient {

        private final List<UUID> created = new ArrayList<>();
        private final List<UUID> revoked = new ArrayList<>();
        private final Map<UUID, PipelineTemplateSummary> templates = new ConcurrentHashMap<>();

        @Override
        public Optional<PipelineDefinitionSummary> findDefinition(UUID tenantId, UUID definitionId) {
            return Optional.of(new PipelineDefinitionSummary(definitionId, "release", true));
        }

        @Override
        public Optional<PipelineTemplateSummary> findTemplate(UUID tenantId, UUID templateId) {
            return Optional.ofNullable(templates.get(templateId));
        }

        @Override
        public void requirePortableTemplate(UUID tenantId, UUID templateId) {}

        @Override
        public int portableTemplateSizeBytes(UUID tenantId, UUID templateId) {
            return 0;
        }

        @Override
        public PipelineGrant createGrant(Principal caller, TenantId tenant, PipelineGrantRequest request, Instant now) {
            UUID id = UUID.randomUUID();
            created.add(id);
            return new PipelineGrant(
                    id,
                    tenant.value(),
                    request.direction(),
                    request.counterpartyTenantId(),
                    request.upstreamDefinitionId(),
                    request.downstreamDefinitionId(),
                    request.scopes(),
                    request.enabled() == null || request.enabled(),
                    request.expiresAtEpochMillis() == null
                            ? null
                            : Instant.ofEpochMilli(request.expiresAtEpochMillis()),
                    caller.id(),
                    null,
                    now,
                    now);
        }

        @Override
        public void revokeGrant(Principal caller, TenantId tenant, UUID grantId, Instant now) {
            revoked.add(grantId);
        }
    }

    private static final class RecordingShares implements PipelineShareClient {

        private final List<PipelineTemplateShare> rows = new ArrayList<>();

        @Override
        public Optional<PipelineTemplateShare> findByPair(UUID tenantId, UUID templateId, UUID granteeTenantId) {
            return rows.stream()
                    .filter(row -> row.tenantId().equals(tenantId)
                            && row.templateId().equals(templateId)
                            && row.granteeTenantId().equals(granteeTenantId))
                    .findFirst();
        }

        @Override
        public int countForTemplate(UUID tenantId, UUID templateId) {
            return (int) rows.stream()
                    .filter(row -> row.templateId().equals(templateId))
                    .count();
        }

        @Override
        public PipelineTemplateShare create(PipelineTemplateShare share) {
            rows.add(share);
            return share;
        }
    }

    private static final class RecordingAudit implements AuditRecorder {

        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }

    private static final class RecordingSaga implements SagaStore {

        private final Map<UUID, List<SagaStep>> rows = new ConcurrentHashMap<>();

        @Override
        public void append(SagaStep step) {
            rows.computeIfAbsent(step.sagaId(), _ -> new ArrayList<>()).add(step);
        }

        @Override
        public List<SagaStep> steps(UUID sagaId) {
            return List.copyOf(rows.getOrDefault(sagaId, List.of()));
        }

        private List<String> states() {
            return rows.values().stream()
                    .flatMap(List::stream)
                    .map(step -> step.state() + ":" + step.operation())
                    .toList();
        }
    }
}
