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
import com.lightningpom.core.port.AgentSessionCloser;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import java.time.Instant;

/** Suspends or restores a tenant; the login path and every authenticated request read this state. */
public final class SetTenantStatusUseCase {

    public static final String VERB = "platform.tenant.status";

    private final TenantStore tenants;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final PlatformAdminStore admins;
    private final TerminalSessionCloser terminals;
    private final SessionRegistry sessions;
    private final AgentSessionCloser agentSessions;

    public SetTenantStatusUseCase(
            TenantStore tenants,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            PlatformAdminStore admins,
            TerminalSessionCloser terminals,
            SessionRegistry sessions,
            AgentSessionCloser agentSessions) {
        this.tenants = tenants;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.admins = admins;
        this.terminals = terminals;
        this.sessions = sessions;
        this.agentSessions = agentSessions;
    }

    public void set(Principal caller, TenantId tenant, String status, Instant now) {
        RoleBasedAuthorizer.requirePlatformAdmin(admins, caller);
        TenantStatus wanted;
        try {
            wanted = TenantStatus.valueOf(status);
        } catch (RuntimeException bad) {
            throw new IllegalArgumentException("status must be ACTIVE or SUSPENDED");
        }
        unitOfWork.run(() -> {
            tenants.setStatus(tenant, wanted);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    VERB,
                    AuditTargets.TENANT + tenant,
                    AuditDetails.of("status", wanted.name()),
                    now));
            return null;
        });
        if (wanted == TenantStatus.SUSPENDED) {
            // Both halves of "signed in" are closed here: the terminal websockets, and the operators' own
            // sessions in this tenant. A session whose row is gone meets no live registry entry at its next
            // request; the HTTP filter would refuse it anyway - this ends it now instead of one 403 at a time.
            terminals.closeTenant(tenant, "tenant_suspended");
            sessions.revokeTenant(tenant);
            agentSessions.closeTenant(tenant, "tenant_suspended");
        }
    }
}
