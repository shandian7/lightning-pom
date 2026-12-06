package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.invite.CrossTenantInvite;
import com.lightningpom.core.invite.CrossTenantInvite.InviteType;
import com.lightningpom.core.invite.CrossTenantInvite.OfferedSide;
import com.lightningpom.core.invite.CrossTenantInviteStore;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineHookRateLimitException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.security.MessageDigest;
import java.time.Instant;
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

    private static final Instant T0 = Instant.parse("2026-12-06T10:00:00Z");
    private static final TenantId HOME = TenantId.STANDALONE;
    private static final UUID DEFINITION = UUID.randomUUID();

    private final RecordingInvites invites = new RecordingInvites();
    private final ManageCrossTenantInvitesUseCase useCase = new ManageCrossTenantInvitesUseCase(
            invites,
            null,
            null,
            null,
            null,
            crossTenantOn(),
            new RecordingAudit(),
            UnitOfWork.direct());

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
                () -> useCase.redeem(owner(HOME), HOME, "pgi_nope", null, T0));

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
                        () -> useCase.redeem(owner(HOME), HOME, "code-used", null, T0))
                .getMessage()
                .contains("no uses left"));

        CrossTenantInvite revoked = inviteWithCode("code-revoked", 1, 0, T0.plusSeconds(60), T0.plusSeconds(1));
        invites.put(revoked.tokenHash(), revoked);
        assertTrue(assertThrows(
                        IllegalArgumentException.class,
                        () -> useCase.redeem(owner(HOME), HOME, "code-revoked", null, T0))
                .getMessage()
                .contains("revoked"));

        CrossTenantInvite expired = inviteWithCode("code-expired", 1, 0, T0.minusSeconds(1), null);
        invites.put(expired.tokenHash(), expired);
        assertTrue(assertThrows(
                        IllegalArgumentException.class,
                        () -> useCase.redeem(owner(HOME), HOME, "code-expired", null, T0))
                .getMessage()
                .contains("expired"));
    }

    /** A code is a capability for another tenant; redeeming your own would mint a within-tenant pair. */
    @Test
    void theIssuingTenantCannotRedeemItsOwnCode() {
        CrossTenantInvite invite = inviteWithCode("code-self", 1, 0, T0.plusSeconds(60), null);
        invites.put(invite.tokenHash(), invite);

        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> useCase.redeem(owner(HOME), HOME, "code-self", null, T0));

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
            assertThrows(IllegalArgumentException.class, () -> useCase.redeem(caller, HOME, code, null, T0));
        }

        // The eleventh attempt from the same account stops at the door, before the code is even looked up.
        assertThrows(
                PipelineHookRateLimitException.class,
                () -> useCase.redeem(caller, HOME, "pgi_missing-again", null, T0));
    }

    private static CrossTenantInvite invite(int maxUses, Instant expiresAt, Instant revokedAt) {
        return inviteWithCode("code-" + UUID.randomUUID(), maxUses, 0, expiresAt, revokedAt);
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
                T0);
    }

    /** One use already spent of a single-use code: the conditional update would match nothing. */
    private static CrossTenantInvite inviteUsed() {
        return inviteWithCode("code-used", 1, 1, T0.plusSeconds(60), null);
    }

    private static String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).toLowerCase(java.util.Locale.ROOT);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** An in-memory stand-in; the production guard lives in the conditional update the JDBC store runs. */
    private static final class RecordingInvites implements CrossTenantInviteStore {

        private final Map<String, CrossTenantInvite> rows = new ConcurrentHashMap<>();
        private int redeems;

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
            return 1;
        }

        @Override
        public int revoke(UUID id, UUID tenantId, Instant now) {
            return 0;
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

    /** Records nothing but must exist: the use case appends through it on every write. */
    private static final class RecordingAudit implements AuditRecorder {

        @Override
        public void append(AuditEvent event) {}

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return new ArrayList<>();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return new ArrayList<>();
        }
    }
}
