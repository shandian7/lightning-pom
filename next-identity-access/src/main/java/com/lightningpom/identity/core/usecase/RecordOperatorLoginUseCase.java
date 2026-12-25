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
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Writes a successful sign-in into the audit chain and opens its registry row.
 *
 * <p>Only successes come through here. A failed attempt has no verified caller to attribute and no
 * tenant to file it under, and an append-only chain that anyone can extend by typing a wrong password
 * turns the audit store into the thing that gets exhausted instead of the thing that records the
 * exhaustion. Failures are logged, not chained.
 *
 * <p>The registry write is here rather than in the controller because it is the same fact as the event: a
 * session that is now live. Both happen in one unit of work, so a chain append that fails cannot leave a row
 * that lets a session work without a sign-in record, and a row that fails cannot leave a sign-in record for a
 * session nobody can use.
 *
 * <p>{@code previousDigest} is the token a browser was already carrying when it signed in again. The same
 * {@code HttpSession} often survives the second login (the CSRF endpoint created it), so without removing the
 * old row the list would show a session that no longer exists until the stale collector reached it.
 */
public final class RecordOperatorLoginUseCase {

    public static final String ACTION = "identity.login";

    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SessionRegistry sessions;

    public RecordOperatorLoginUseCase(AuditRecorder audit, UnitOfWork unitOfWork, SessionRegistry sessions) {
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
    }

    public void record(
            Principal caller, String sourceAddress, String previousDigest, String sessionDigest, Instant now) {
        record(caller, sourceAddress, previousDigest, sessionDigest, now, null, null);
    }

    /**
     * The same sign-in, with the two facts an external issuer adds: which transport proved the person, and whether
     * the session still owes a second factor. A password login keeps the original five-argument shape, so its chain
     * rows read exactly as they did before OIDC existed.
     */
    public void record(
            Principal caller,
            String sourceAddress,
            String previousDigest,
            String sessionDigest,
            Instant now,
            String via,
            String mfa) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(sessionDigest, "sessionDigest");
        String detail;
        if (via == null) {
            detail = AuditDetails.of("source", sourceAddress, "roles", caller.roles());
        } else {
            detail = AuditDetails.of("source", sourceAddress, "roles", caller.roles(), "via", via, "mfa", mfa);
        }
        unitOfWork.run(() -> {
            audit.append(AuditEvent.of(caller.tenant(), caller.id(), ACTION, AuditTargets.SESSION, detail, now));
            if (previousDigest != null && !previousDigest.isBlank()) {
                sessions.remove(previousDigest);
            }
            sessions.register(UUID.randomUUID(), caller.userId(), caller.tenant(), sessionDigest, now);
            // The collector lives on this write for the same reason the other age-based collectors live on a
            // beat or a finish: the platform deliberately has no scheduler, and a login is the one write every
            // deployment makes often enough to keep the table bounded.
            sessions.deleteStale(now.minus(SessionRegistry.STALE_AFTER));
            return null;
        });
    }
}
