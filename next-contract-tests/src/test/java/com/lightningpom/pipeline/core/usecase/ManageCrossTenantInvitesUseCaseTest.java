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

import static com.lightningpom.core.invite.CrossTenantInvite.InviteType;
import static com.lightningpom.core.invite.CrossTenantInvite.OfferedSide;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.invite.CrossTenantInvite;
import com.lightningpom.core.invite.CrossTenantInviteStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineHookRateLimitException;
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
import com.lightningpom.identity.core.usecase.ManageCrossTenantInvitesUseCase;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplate;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateStore;
import java.lang.reflect.Proxy;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;

/**
 * The guards that keep an invite from becoming either a cross-tenant read or a double-spend, tested directly
 * rather than through HTTP because every interesting case refuses before any collaborator is consulted.
 *
 * <p>Name resolution and the grant/share filing behind a successful redemption pull in the whole pipeline
 * domain; this class pins the boundaries around them - who may even ask, what makes a code unusable, and
 * that a burst of guesses stops at the door instead of reaching the table.
 */
class ManageCrossTenantInvitesUseCaseTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-12-06T10:00:00Z");
    private static final TenantId HOME = TenantId.STANDALONE;
    private static final UUID DEFINITION = UUID.randomUUID();

    private static final TenantId RECEIVER = new TenantId(UUID.randomUUID());

    private final RecordingInvites invites = new RecordingInvites();
    private final RecordingTemplates templates = new RecordingTemplates();
    private final RecordingShares shares = new RecordingShares();
    private final RecordingAudit audit = new RecordingAudit();
    private final RecordingPipelines pipelines = new RecordingPipelines();
    private final RecordingSaga sagaSteps = new RecordingSaga();
    private final ManageCrossTenantInvitesUseCase useCase = new ManageCrossTenantInvitesUseCase(
            invites,
            pipelines,
            shares,
            crossTenantOn(),
            audit,
            UnitOfWork.direct(),
            new SagaCoordinator(sagaSteps, Clock.fixed(BASE_INSTANT, ZoneOffset.UTC)));

    private static PipelineFeatures crossTenantOn() {
        return new PipelineFeatures(false, false, false, false, false, false, false, false, true, true, false);
    }

    private static Principal owner(TenantId tenant) {
        return new Principal(UUID.randomUUID().toString(), tenant, Set.of(Role.OWNER));
    }

    @Test
    void anUnknownCodeIsRefusedBeforeAnythingElseIsConsulted() {
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> useCase.redeem(owner(HOME), HOME, "pgi_nope", null, BASE_INSTANT));

        assertTrue(failure.getMessage().contains("unknown"), failure.getMessage());
        assertEquals(0, invites.redeems);
    }

    /**
     * Each unusable state has its own sentence: somebody pasting a dead code must be told which clock stopped
     * it, and merging them would make a retry look like a bug.
     */
    @Test
    void revokedExpiredAndExhaustedCodesAreEachRefusedWithTheirOwnReason() {
        CrossTenantInvite base = inviteUsed();
        invites.put(base.tokenHash(), base);
        assertTrue(assertThrows(
                        IllegalArgumentException.class,
                        () -> useCase.redeem(owner(HOME), HOME, "code-used", null, BASE_INSTANT))
                .getMessage()
                .contains("no uses left"));

        CrossTenantInvite revoked =
                inviteWithCode("code-revoked", 1, 0, BASE_INSTANT.plusSeconds(60), BASE_INSTANT.plusSeconds(1));
        invites.put(revoked.tokenHash(), revoked);
        assertTrue(assertThrows(
                        IllegalArgumentException.class,
                        () -> useCase.redeem(owner(HOME), HOME, "code-revoked", null, BASE_INSTANT))
                .getMessage()
                .contains("revoked"));

        CrossTenantInvite expired = inviteWithCode("code-expired", 1, 0, BASE_INSTANT.minusSeconds(1), null);
        invites.put(expired.tokenHash(), expired);
        assertTrue(assertThrows(
                        IllegalArgumentException.class,
                        () -> useCase.redeem(owner(HOME), HOME, "code-expired", null, BASE_INSTANT))
                .getMessage()
                .contains("expired"));
    }

    /** A code is a capability for another tenant; redeeming your own would mint a within-tenant pair. */
    @Test
    void theIssuingTenantCannotRedeemItsOwnCode() {
        CrossTenantInvite invite = inviteWithCode("code-self", 1, 0, BASE_INSTANT.plusSeconds(60), null);
        invites.put(invite.tokenHash(), invite);

        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> useCase.redeem(owner(HOME), HOME, "code-self", null, BASE_INSTANT));

        assertTrue(failure.getMessage().contains("inside the issuing tenant"), failure.getMessage());
        assertEquals(0, invites.redeems);
    }

    /**
     * Ten attempts a minute, then refusal. The cap counts attempts, not successes, which is what turns a
     * guessed-prefix enumeration into a quiet waste of the attacker's time.
     */
    @Test
    void aBurstOfRedemptionAttemptsIsCutOffAfterTen() {
        Principal caller = owner(HOME);
        for (int attempt = 0; attempt < 10; attempt += 1) {
            String code = "pgi_missing-" + attempt;
            assertThrows(IllegalArgumentException.class, () -> useCase.redeem(caller, HOME, code, null, BASE_INSTANT));
        }

        // The eleventh attempt from the same account stops at the door, before the code is even looked up.
        assertThrows(
                PipelineHookRateLimitException.class,
                () -> useCase.redeem(caller, HOME, "pgi_missing-again", null, BASE_INSTANT));
    }

    @Test
    void createsPreviewsAndListsAGrantInviteWithoutReturningItsHash() {
        Principal owner = owner(HOME);

        ManageCrossTenantInvitesUseCase.CreatedInvite created = useCase.create(
                owner,
                HOME,
                new ManageCrossTenantInvitesUseCase.CreateRequest(
                        InviteType.GRANT, DEFINITION, OfferedSide.UPSTREAM, 2, null),
                BASE_INSTANT);

        assertTrue(created.token().startsWith("pgi_"));
        assertEquals(BASE_INSTANT.plus(ManageCrossTenantInvitesUseCase.DEFAULT_TTL), created.expiresAt());
        CrossTenantInvite stored =
                invites.findByTokenHash(sha256Hex(created.token())).orElseThrow();
        assertEquals(2, stored.maxUses());

        ManageCrossTenantInvitesUseCase.InvitePreview preview =
                useCase.preview(owner(RECEIVER), created.token(), BASE_INSTANT);
        assertEquals(InviteType.GRANT, preview.inviteType());
        assertEquals("release", preview.remoteResourceName());
        assertEquals(OfferedSide.UPSTREAM, preview.remoteSide());

        invites.listRows.add(stored);
        var mine = useCase.mine(owner, HOME, new PageRequest(1, 20), BASE_INSTANT);
        assertEquals(1, mine.total());
        assertEquals("PENDING", mine.records().getFirst().state());
        assertEquals(2, mine.records().getFirst().maxUses());
        useCase.revoke(owner, HOME, stored.id(), BASE_INSTANT);
        assertEquals(stored.id(), invites.revokedId);
    }

    @Test
    void redeemsATemplateShareAndAuditsBothTenants() {
        PipelineTemplate template = template(DEFINITION, HOME.value());
        templates.rows.put(DEFINITION, template);
        CrossTenantInvite invite = new CrossTenantInvite(
                UUID.randomUUID(),
                sha256Hex("tsi-code"),
                InviteType.TEMPLATE_SHARE,
                HOME.value(),
                "owner-1",
                DEFINITION,
                null,
                1,
                0,
                BASE_INSTANT.plusSeconds(3600),
                null,
                BASE_INSTANT);
        invites.put(invite.tokenHash(), invite);
        Principal receiver = owner(RECEIVER);

        var redeemed = useCase.redeem(receiver, RECEIVER, "tsi-code", null, BASE_INSTANT);

        assertEquals(InviteType.TEMPLATE_SHARE, redeemed.kind());
        assertEquals(1, shares.rows.size());
        PipelineTemplateShare share = shares.rows.getFirst();
        assertEquals(HOME.value(), share.tenantId());
        assertEquals(RECEIVER.value(), share.granteeTenantId());
        assertEquals(2, audit.events.size());
        assertEquals(RECEIVER, audit.events.get(0).tenant());
        assertEquals(HOME, audit.events.get(1).tenant());
    }

    @Test
    void aLostConditionalRedemptionIsAConflictBeforeAnyShareIsWritten() {
        CrossTenantInvite invite = inviteWithCode("race-code", 1, 0, BASE_INSTANT.plusSeconds(60), null);
        invites.put(invite.tokenHash(), invite);
        invites.redeemResult = 0;

        assertThrows(
                PipelineConflictException.class,
                () -> useCase.redeem(owner(RECEIVER), RECEIVER, "race-code", DEFINITION, BASE_INSTANT));
        assertEquals(0, shares.rows.size());
    }

    @Test
    void aClaimThatLosesTheRaceRevokesTheGrantFiledForIt() {
        CrossTenantInvite invite = inviteWithCode("race-grant", 1, 0, BASE_INSTANT.plusSeconds(60), null);
        invites.put(invite.tokenHash(), invite);
        invites.redeemResult = 0;

        assertThrows(
                PipelineConflictException.class,
                () -> useCase.redeem(owner(RECEIVER), RECEIVER, "race-grant", UUID.randomUUID(), BASE_INSTANT));

        assertEquals(1, pipelines.created.size(), "the grant was filed before the conditional claim");
        assertEquals(
                pipelines.created,
                pipelines.revoked,
                "the grant filed for a code that was never consumed is revoked by the compensating step");
        assertEquals(
                List.of("DONE:pipeline-grant.create", "COMPENSATED:pipeline-grant.create"),
                sagaSteps.states(),
                "the saga ledger shows the forward attempt and its compensation");
    }

    private PipelineStore definitionStore() {
        return proxy(PipelineStore.class, (proxy, method, args) -> switch (method.getName()) {
            case "findDefinition" -> Optional.of(definition());
            case "toString" -> "PipelineStore proxy";
            default -> defaultValue(method.getReturnType());
        });
    }

    private PipelineDefinition definition() {
        return new PipelineDefinition(
                DEFINITION,
                HOME.value(),
                "release",
                "",
                true,
                1,
                1,
                "owner-1",
                BASE_INSTANT,
                "owner-1",
                BASE_INSTANT,
                null,
                List.of());
    }

    private static PipelineTemplate template(UUID id, UUID tenantId) {
        return new PipelineTemplate(
                id,
                tenantId,
                "release template",
                "",
                1,
                List.of(),
                "owner-1",
                "owner-1",
                BASE_INSTANT,
                BASE_INSTANT,
                null);
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return null;
    }

    /** Built the way the service stores one: the row keys on the SHA-256 hex, never on the plaintext. */
    private static CrossTenantInvite inviteWithCode(
            String code, int maxUses, int usedCount, Instant expiresAt, Instant revokedAt) {
        return new CrossTenantInvite(
                UUID.randomUUID(),
                sha256Hex(code),
                InviteType.GRANT,
                HOME.value(),
                "owner-1",
                DEFINITION,
                OfferedSide.UPSTREAM,
                maxUses,
                usedCount,
                expiresAt,
                revokedAt,
                BASE_INSTANT);
    }

    /** One use already spent of a single-use code: the conditional update would match nothing. */
    private static CrossTenantInvite inviteUsed() {
        return inviteWithCode("code-used", 1, 1, BASE_INSTANT.plusSeconds(60), null);
    }

    private static String sha256Hex(String text) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).toLowerCase(java.util.Locale.ROOT);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** An in-memory stand-in; the production guard lives in the conditional update the JDBC store runs. */
    private static final class RecordingInvites implements CrossTenantInviteStore {

        private final Map<String, CrossTenantInvite> rows = new ConcurrentHashMap<>();
        private final List<CrossTenantInvite> listRows = new ArrayList<>();
        private int redeems;
        private int redeemResult = 1;
        private UUID revokedId;

        void put(String hash, CrossTenantInvite invite) {
            rows.put(hash, invite);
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
            redeems += 1;
            return redeemResult;
        }

        @Override
        public int revoke(UUID id, UUID tenantId, Instant now) {
            revokedId = id;
            return 1;
        }

        @Override
        public List<CrossTenantInvite> listByIssuer(UUID tenantId, int limit, long offset) {
            return List.copyOf(listRows);
        }

        @Override
        public int countByIssuer(UUID tenantId) {
            return listRows.size();
        }
    }

    private static final class RecordingTemplates implements PipelineTemplateStore {
        private final Map<UUID, PipelineTemplate> rows = new ConcurrentHashMap<>();

        @Override
        public Optional<PipelineTemplate> find(UUID tenantId, UUID templateId) {
            return Optional.ofNullable(rows.get(templateId));
        }

        @Override
        public Optional<PipelineTemplate> findByName(UUID tenantId, String name) {
            return Optional.empty();
        }

        @Override
        public List<PipelineTemplate> templates(UUID tenantId, String name, int limit, long offset) {
            return List.copyOf(rows.values());
        }

        @Override
        public int countTemplates(UUID tenantId, String name) {
            return rows.size();
        }

        @Override
        public void create(PipelineTemplate template) {
            rows.put(template.id(), template);
        }

        @Override
        public boolean update(PipelineTemplate template, long expectedVersion) {
            rows.put(template.id(), template);
            return true;
        }

        @Override
        public boolean softDelete(UUID tenantId, UUID templateId, Instant at) {
            return rows.remove(templateId) != null;
        }
    }

    private static final class RecordingShares implements PipelineShareClient {
        private final List<PipelineTemplateShare> rows = new ArrayList<>();

        @Override
        public PipelineTemplateShare create(PipelineTemplateShare share) {
            rows.add(share);
            return share;
        }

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
    }

    /** Records nothing but must exist: the use case appends through it on every write. */
    private static final class RecordingAudit implements AuditRecorder {
        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return new ArrayList<>();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return new ArrayList<>();
        }
    }

    /** The owning pipeline service's read side, answered from the same in-memory template rows. */
    private final class RecordingPipelines implements PipelineClient {

        private final List<UUID> created = new ArrayList<>();
        private final List<UUID> revoked = new ArrayList<>();

        @Override
        public Optional<PipelineDefinitionSummary> findDefinition(UUID tenantId, UUID definitionId) {
            return Optional.of(new PipelineDefinitionSummary(definitionId, "release", true));
        }

        @Override
        public Optional<PipelineTemplateSummary> findTemplate(UUID tenantId, UUID templateId) {
            return Optional.ofNullable(ManageCrossTenantInvitesUseCaseTest.this.templates.rows.get(templateId))
                    .map(template -> new PipelineTemplateSummary(template.id(), template.name()));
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
