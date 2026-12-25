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
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Ends one signed-in session another person can see.
 *
 * <p>The public id is not a capability: the row is found by id <em>and</em> the caller's tenant, so an id from
 * another tenant deletes nothing. That is also why a missed id answers 400 rather than 403 or 404 - the caller
 * is entitled to act here, and the delivery does not confirm whether an id exists somewhere they cannot see.
 *
 * <p>Only the row is removed. The session itself is the container's, and the next request carrying it is what
 * notices: the session filter finds no row, invalidates the session and lets the security chain answer 401. A
 * request already in flight finishes with the identity it started with - the guarantee is "from the next
 * request", the same one every other eviction in this slice gives.
 */
public final class EvictOperatorSessionUseCase {

    public static final String ACTION = "identity.session.evict";

    private final SessionRegistry sessions;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public EvictOperatorSessionUseCase(SessionRegistry sessions, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
    }

    public void evict(Principal caller, String sessionId, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.EVICT_SESSION, caller.tenant());
        UUID id = parse(sessionId);
        String owner = sessions.listInTenant(caller.tenant(), Instant.EPOCH).stream()
                .filter(session -> session.id().equals(id))
                .map(session -> session.userId().toString())
                .findFirst()
                .orElse(null);
        RoleBasedAuthorizer.requireRow(caller, Action.EVICT_SESSION, ResourceType.SESSION, caller.tenant(), id, owner);

        unitOfWork.run(() -> {
            // The delete is the guard: zero rows means the id is unknown here or belongs to another tenant, and
            // both answers are the same sentence on purpose.
            if (sessions.removeInTenant(id, caller.tenant()) == 0) {
                throw new IllegalArgumentException("no live session with that id in this tenant");
            }
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.SESSION_ID + id,
                    AuditDetails.of("subject", "session", "signedOut", true, "count", 1),
                    now));
            return null;
        });
    }

    private static UUID parse(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId is required");
        }
        try {
            return UUID.fromString(sessionId);
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("sessionId must be the id the session list shows");
        }
    }
}
