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
package com.lightningpom.core.usecase;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.variable.TenantVariableStore;
import java.time.Instant;

/**
 * Removes one tenant variable.
 *
 * <p>The answer says whether this call removed the row, so a console can tell "deleted" from "already gone"
 * without a second read. The audit row is written either way: a delete of a name that no longer exists is still
 * an operator's attempt to remove configuration, and the chain is where that intent belongs.
 */
public final class DeleteTenantVariableUseCase {

    public static final String ACTION = "identity.tenant.variable.delete";

    private final TenantVariableStore store;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public DeleteTenantVariableUseCase(TenantVariableStore store, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.store = store;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public boolean delete(Principal caller, String key, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_TENANT_VARIABLES, caller.tenant());
        return unitOfWork.run(() -> {
            boolean removed = store.delete(caller.tenant(), key);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.TENANT_VARIABLE,
                    AuditDetails.of("variable", key, "removed", removed),
                    now));
            return removed;
        });
    }
}
