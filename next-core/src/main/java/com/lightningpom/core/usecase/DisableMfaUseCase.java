package com.lightningpom.core.usecase;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.MfaCodeRejectedException;
import com.lightningpom.core.identity.MfaNotEnrolledException;
import com.lightningpom.core.identity.MfaPolicy;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.MfaSecretCipher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Totp;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Removes the caller's own second factor, proving possession of it first.
 *
 * <p>OWNER and OPERATOR cannot do this while they hold those roles: the requirement is a property of the role, and
 * letting the person it protects switch it off would make the policy advisory. An OBSERVER, for whom the factor is
 * optional, may remove it with a current code.
 */
public final class DisableMfaUseCase {

    public static final String ACTION = "identity.mfa.disable";

    private final MfaStore store;
    private final MfaSecretCipher cipher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SessionRegistry sessions;
    private final UserStore users;

    public DisableMfaUseCase(
            MfaStore store,
            MfaSecretCipher cipher,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            UserStore users) {
        this.store = Objects.requireNonNull(store, "store");
        this.cipher = Objects.requireNonNull(cipher, "cipher");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.users = Objects.requireNonNull(users, "users");
    }

    public void disable(Principal caller, String code, String currentDigest, Instant now) {
        UUID userId = caller.userId();
        // The factor is a global row, so the rule about it cannot be read from the tenant this request happens to
        // stand in. An OWNER of A who is only an OBSERVER of B used to stand in B and delete a factor that still
        // guards A; the membership list is the account's whole answer, and any privileged tenant closes the door.
        boolean privilegedAnywhere =
                users.membershipsOf(userId).stream().anyMatch(membership -> MfaPolicy.requiredFor(membership.roles()));
        if (privilegedAnywhere) {
            throw new AuthorizationException(
                    "this account holds a role that requires a second factor in at least one tenant; only an OWNER"
                            + " can reset it, and the person must enroll again on the next sign-in");
        }
        MfaStore.MfaRecord record =
                store.find(userId).filter(MfaStore.MfaRecord::confirmed).orElseThrow(MfaNotEnrolledException::new);
        byte[] secret = cipher.decrypt(userId, record.secretCiphertext());
        Totp.Verification verification = Totp.verify(secret, code, now, record.lastUsedStep());
        if (!verification.accepted()) {
            throw new MfaCodeRejectedException(verification.replayed());
        }

        unitOfWork.run(() -> {
            store.delete(userId);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.USER + userId,
                    AuditDetails.of("subject", "mfa", "outcome", "disabled"),
                    now));
            if (currentDigest == null || currentDigest.isBlank()) {
                sessions.revokeAll(userId);
            } else {
                sessions.revokeAllExcept(userId, currentDigest);
            }
            return null;
        });
    }
}
