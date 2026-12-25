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
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The platform administrator list, deliberately not a tenant role. */
public final class ManagePlatformAdminsUseCase {

    public static final String GRANT = "platform.admin.grant";
    public static final String REVOKE = "platform.admin.revoke";

    private final PlatformAdminStore admins;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ManagePlatformAdminsUseCase(PlatformAdminStore admins, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.admins = admins;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public List<UUID> list(Principal caller) {
        requireAdmin(caller);
        return admins.list();
    }

    public void grant(Principal caller, UUID userId, Instant now) {
        requireAdmin(caller);
        unitOfWork.run(() -> {
            admins.grant(userId, caller.id(), now);
            // The platform-admin flag is part of the snapshot and it is global to the person, so every tenant
            // pair they stand in moves - the store bumps them all.
            admins.bumpPermissionVersion(userId);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    GRANT,
                    AuditTargets.USER + userId,
                    AuditDetails.of(
                            "subject",
                            "platform-admin",
                            "sessionTenant",
                            caller.tenant().toString()),
                    now));
            return null;
        });
    }

    public void revoke(Principal caller, UUID userId, Instant now) {
        requireAdmin(caller);
        unitOfWork.run(() -> {
            admins.revokeUnlessLast(userId);
            admins.bumpPermissionVersion(userId);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    REVOKE,
                    AuditTargets.USER + userId,
                    AuditDetails.of(
                            "subject",
                            "platform-admin",
                            "sessionTenant",
                            caller.tenant().toString()),
                    now));
            return null;
        });
    }

    private void requireAdmin(Principal caller) {
        if (!admins.exists(UUID.fromString(caller.id()))) {
            throw new AuthorizationException("principal " + caller.id() + " is not a platform administrator");
        }
    }
}
