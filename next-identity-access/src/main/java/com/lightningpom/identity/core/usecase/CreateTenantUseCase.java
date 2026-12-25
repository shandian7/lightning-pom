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
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.TenantVisibility;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.identity.core.identity.AccountPolicy;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * Opens a second tenant and puts the caller at the top of it.
 *
 * <p>This is the piece that makes the rest of the tenant entry reachable. Adding a membership is only allowed
 * inside the tenant the caller already stands in — that is what {@code RoleBasedAuthorizer} enforces, and it is
 * worth the restriction — so without a way to <em>found</em> a tenant, a person would have no second tenant to
 * be a member of and no way to enter one. Every endpoint in this area would be a machine with no switch.
 *
 * <p>The founding event is written into the <b>new</b> tenant's chain, not the creator's. It is the first link
 * of that chain, and a reader of tenant B's history should be able to ask "how did this tenant come to exist and
 * who owns it" without already knowing which tenant to look in. It doubles as the proof that a per-tenant chain
 * head allocates for a tenant that has never had an event: the counter starts at one here rather than
 * somewhere else.
 *
 * <p>The creator gets OWNER and nothing else. Roles they already hold in their own tenant are not copied —
 * a new tenant starts with the one relationship that had to exist for anyone to be able to act in it.
 */
public final class CreateTenantUseCase {

    public static final String ACTION = "identity.tenant.create";

    private final TenantStore tenants;
    private final UserStore users;
    private final RbacBootstrap rbacBootstrap;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public CreateTenantUseCase(TenantStore tenants, UserStore users, AuditRecorder audit, UnitOfWork unitOfWork) {
        this(tenants, users, null, audit, unitOfWork);
    }

    public CreateTenantUseCase(
            TenantStore tenants,
            UserStore users,
            RbacBootstrap rbacBootstrap,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.tenants = tenants;
        this.users = users;
        this.rbacBootstrap = rbacBootstrap;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public TenantId create(Principal caller, String displayName, Instant now) {
        return create(caller, displayName, TenantVisibility.PUBLIC, now);
    }

    /** The same founding with a listing decision: {@code PUBLIC} puts the tenant on the pre-sign-in directory,
     *  {@code HIDDEN} keeps it off while sign-in by id (or the {@code ?tenant=} link) still works. */
    public TenantId create(Principal caller, String displayName, TenantVisibility visibility, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.CREATE_TENANT, caller.tenant());
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("a tenant needs a display name; it is the only thing a person "
                    + "choosing between tenants can read");
        }
        if (displayName.length() > AccountPolicy.MAX_DISPLAY_NAME_CHARS) {
            // The column is 128 and the refusal belongs here: letting it fail as a truncation or as a database
            // error would turn a typo into a 500 in the middle of a founding event. The same constant bounds the
            // account's display name, because both columns declare 128 and an operator moving between the two
            // doors should meet one rule, not two.
            throw new IllegalArgumentException("a tenant display name is at most "
                    + AccountPolicy.MAX_DISPLAY_NAME_CHARS + " characters, got " + displayName.length());
        }

        TenantId tenant = new TenantId(UUID.randomUUID());
        unitOfWork.run(() -> {
            tenants.create(tenant, displayName.trim(), now);
            tenants.setVisibility(tenant, visibility);
            if (rbacBootstrap != null) {
                rbacBootstrap.initializeTenant(tenant, now);
            }
            users.addMembership(caller.userId(), tenant, Set.of(Role.OWNER), now);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    ACTION,
                    AuditTargets.TENANT,
                    AuditDetails.of(
                            "name",
                            displayName.trim(),
                            "founder",
                            caller.id(),
                            "roles",
                            "[OWNER]",
                            "visibility",
                            visibility.name()),
                    now));
            return null;
        });
        return tenant;
    }
}
