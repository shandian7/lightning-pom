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
import com.lightningpom.core.Uuids;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PlatformAdminGuard;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Lets an OWNER clear somebody else's second factor after that person loses the device.
 *
 * <p>Without this a lost authenticator is a permanent lockout: the factor is required for the role, and no code
 * can be produced to remove it. The reset is the administrative counterpart of {@code DisableMfaUseCase} and
 * carries the same reach rule as the password reset - the account must hold a role in the tenant the caller is
 * standing in, and "no such account" is answered with the same sentence as "not one of yours".
 *
 * <p>Resetting yourself is refused because it would bypass the code that disabling your own factor requires.
 */
public final class ResetMemberMfaUseCase {

    public static final String ACTION = "identity.mfa.reset";

    private final UserStore users;
    private final MfaStore store;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SessionRegistry sessions;
    private final PlatformAdminStore admins;

    public ResetMemberMfaUseCase(
            UserStore users,
            MfaStore store,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            PlatformAdminStore admins) {
        this.users = Objects.requireNonNull(users, "users");
        this.store = Objects.requireNonNull(store, "store");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.admins = Objects.requireNonNull(admins, "admins");
    }

    public void reset(Principal caller, String userId, Instant now) {
        TenantId tenant = caller.tenant();
        RoleBasedAuthorizer.require(caller, Action.RESET_MEMBER_MFA, tenant);
        UUID target = Uuids.user(userId);
        RoleBasedAuthorizer.requireRow(
                caller, Action.RESET_MEMBER_MFA, ResourceType.MEMBERSHIP, tenant, target, target.toString());
        if (target.equals(caller.userId())) {
            throw new IllegalArgumentException(
                    "removing your own factor is the disable route, and it requires a " + "current code");
        }
        if (users.rolesOf(target, tenant).isEmpty() || users.findById(target).isEmpty()) {
            throw new IllegalArgumentException(UserStore.NOT_IN_THIS_TENANT);
        }
        PlatformAdminGuard.requireTenantReach(target, caller, admins);

        unitOfWork.run(() -> {
            boolean removed = store.delete(target);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    ACTION,
                    AuditTargets.USER + target,
                    AuditDetails.of("subject", "mfa", "outcome", "reset", "removed", removed),
                    now));
            // Every tenant: the factor is global, and so is the end of it.
            sessions.revokeAll(target);
            return null;
        });
    }
}
