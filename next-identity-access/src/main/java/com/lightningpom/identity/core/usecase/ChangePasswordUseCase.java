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

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.core.identity.AccountPolicy;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * Lets a person replace the secret somebody else chose for them.
 *
 * <p>An administrator can set a colleague's initial password. Without this
 * use case that is permanent: the account would keep an admin-known secret for life, and "the admin gave me
 * this" is exactly the shared-credential state the rest of the design refuses to live with. It is also the
 * only credential route that is <em>not</em> tenant-bounded, because a password is not a tenant resource —
 * {@code Principal.id()} names whose credential changes, so an authenticated caller cannot name anyone else's.
 *
 * <p>The current password is required even though the caller already holds a session. A session proves a
 * login happened at some point in the past, not that the person typing now is the one who logged in, and a
 * credential change is the one request where that gap is not worth anything to an attacker who borrowed an
 * open browser. The CSRF filter is not the answer: it stops another site, not another request from the same
 * browser.
 *
 * <p><b>Other sessions end; this one does not.</b> The same transaction deletes every other
 * session row this account holds, in every tenant, so a credential that was changed because it leaked stops
 * working everywhere the old secret was used. The browser that proved the current password keeps working,
 * which is the same rule applied when a factor is enrolled or removed: the person making the
 * change does not have to sign in again on the machine they are already holding, and everybody else does at
 * their next request.
 *
 * <p>The digest of the current session is a parameter rather than something this class reads from ambient
 * request state, because a use case has no request. {@code null} means the caller could not name its own
 * session; the write then ends <em>every</em> session, which is the failure-closed direction - keeping a
 * session open is the answer that cannot be taken back.
 *
 * <p>Where the record goes: the account is global, the audit chain is not, so the event lands in the chain of
 * the tenant the caller was standing in while changing it. A person with three tenants gets one event in one
 * of them — that is a real limitation of a per-tenant chain plus global credentials, and naming it beats
 * implying that every tenant saw the change.
 */
public final class ChangePasswordUseCase {

    public static final String ACTION = "identity.password.change";

    private final UserStore users;
    private final PasswordHasher hasher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SessionRegistry sessions;

    public ChangePasswordUseCase(
            UserStore users,
            PasswordHasher hasher,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions) {
        this.users = Objects.requireNonNull(users, "users");
        this.hasher = Objects.requireNonNull(hasher, "hasher");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
    }

    /**
     * @param current the secret the caller believes they are using; refused without it
     * @param replacement the new secret, checked against {@link AccountPolicy} and then zeroed in place
     * @param currentDigest the digest of the session making this call, so every other one can end; {@code null}
     *                      ends them all, because a caller that cannot name its own session is not a reason to
     *                      leave somebody else's open
     */
    public void change(Principal caller, char[] current, char[] replacement, String currentDigest, Instant now) {
        UUID person = caller.userId();
        UserAccount account = users.findById(person)
                .orElseThrow(() -> new IllegalArgumentException("the signed-in account is no longer here"));

        if (!account.hasLocalSecret()) {
            throw new IllegalArgumentException(
                    "this account signs in through " + account.origin() + "; it has no local password to change");
        }
        if (!account.isActive()) {
            throw new IllegalArgumentException(
                    "a disabled account cannot change its own password; " + "whoever disabled it has to lift that");
        }
        if (current == null || !hasher.matches(current, account.passwordHash())) {
            throw new WrongPasswordException();
        }
        if (AccountPolicy.weakPassword(replacement)) {
            throw new IllegalArgumentException(
                    "a new password has to be at least " + AccountPolicy.MIN_PASSWORD_LENGTH + " characters");
        }

        String hash = hasher.hash(replacement);
        Arrays.fill(replacement, (char) 0);

        unitOfWork.run(() -> {
            users.updatePassword(person, hash, now);
            int ended = currentDigest == null
                    ? sessions.revokeAll(person)
                    : sessions.revokeAllExcept(person, currentDigest);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.USER + person,
                    AuditDetails.of(
                            "subject", "password", "outcome", "changed", "signedOut", ended > 0, "count", ended),
                    now));
        });
    }

    /**
     * Its own type, because the answer an operator needs after a failed change is "you got the current
     * password wrong" and nothing else — and the HTTP layer maps it to 403 rather than the generic 400 that
     * every other refusal here gets, so a mistyped secret is not confused with a rule the new password broke.
     */
    public static final class WrongPasswordException extends RuntimeException {

        public WrongPasswordException() {
            super("the current password you gave is not the one this account has");
        }
    }
}
