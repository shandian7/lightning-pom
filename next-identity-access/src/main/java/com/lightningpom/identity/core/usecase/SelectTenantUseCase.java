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
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Moves a session that is already proven into one of that person's own other tenants.
 *
 * <p>The caller is taken from the session and the target from the request, and only the second one is
 * client-supplied. That direction matters: the identity is never re-read from a parameter, so a session cannot
 * be steered into someone else's account by naming their user id. What the caller chooses is which of <em>their
 * own</em> memberships to stand in, and the membership table is the only authority for that.
 *
 * <p>Nothing re-verifies the password. A session is the proof; asking again would either mean the session was
 * not proof of anything, or add a step that stops nobody — an operator with an unlocked session is already able
 * to do everything their roles allow in the tenant they are in. What this can widen is <em>which</em> tenant,
 * which is exactly what the audit event is for: after this call, every later action is filed under a new
 * tenant and the chain says who moved it and when.
 *
 * <p>The refusal says only "you are not a member". It does not say whether the tenant exists, and it must not:
 * tenant ids are UUIDs this API never confirms the existence of anywhere else, and a membership check that
 * distinguishes "no such tenant" from "not yours" would be an enumeration oracle for the fleet.
 */
public final class SelectTenantUseCase {

    public static final String ACTION = "identity.tenant.select";

    private final UserStore users;
    private final TenantStore tenants;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public SelectTenantUseCase(UserStore users, TenantStore tenants, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.users = users;
        this.tenants = tenants;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    /**
     * @return the caller as they now are: same person, target tenant, roles held <em>there</em>
     */
    public Principal select(Principal caller, TenantId target, Instant now) {
        UUID person = caller.userId();
        Set<Role> roles = users.rolesOf(person, target);
        if (roles.isEmpty() || tenants.statusOf(target) != TenantStatus.ACTIVE) {
            throw new AuthorizationException("this account holds no role in that tenant");
        }

        Principal moved = new Principal(caller.id(), target, roles);
        unitOfWork.run(() -> {
            // Filed under the tenant being entered, not the one left: from this line forward the chain
            // reader is asking about the target tenant's history, and a switch that only appeared in the
            // old tenant's trail would be invisible exactly where the new permissions start being used.
            audit.append(AuditEvent.of(
                    target,
                    caller.id(),
                    ACTION,
                    AuditTargets.SESSION,
                    AuditDetails.of("from", caller.tenant(), "roles", List.copyOf(roles)),
                    now));
            return null;
        });
        return moved;
    }
}
