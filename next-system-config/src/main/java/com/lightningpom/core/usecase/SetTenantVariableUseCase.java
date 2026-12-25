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
import com.lightningpom.core.variable.TenantVariable;
import com.lightningpom.core.variable.TenantVariableCipher;
import com.lightningpom.core.variable.TenantVariableStore;
import java.time.Instant;

/**
 * Writes one tenant variable, sealing the value when it is declared a secret.
 *
 * <p>A write replaces the row under the same name: the set is a namespace, not a history, and an operator who
 * re-declares {@code DB_HOST} means the new value. {@code createdAt} and {@code createdBy} survive that
 * replacement - "when did this name appear" is a different fact from "who changed it last".
 *
 * <p>The audit row names the variable and whether it is a secret, never the value. That is the same boundary the
 * asset registry keeps: the chain is evidence that the write happened, not a second copy of the configuration.
 */
public final class SetTenantVariableUseCase {

    public static final String ACTION = "identity.tenant.variable.set";

    private final TenantVariableStore store;
    private final TenantVariableCipher cipher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public SetTenantVariableUseCase(
            TenantVariableStore store, TenantVariableCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.store = store;
        this.cipher = cipher;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public TenantVariable set(Principal caller, String key, String value, boolean secret, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_TENANT_VARIABLES, caller.tenant());
        if (value == null) {
            throw new IllegalArgumentException("a variable needs a value");
        }
        TenantVariable existing = store.find(caller.tenant(), key).orElse(null);
        TenantVariable variable = new TenantVariable(
                caller.tenant(),
                key,
                secret ? null : value,
                secret ? cipher.seal(value) : null,
                existing == null ? now : existing.createdAt(),
                existing == null ? caller.id() : existing.createdBy(),
                now,
                caller.id());
        unitOfWork.run(() -> {
            store.save(variable);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.TENANT_VARIABLE,
                    AuditDetails.of(
                            "variable", variable.key(), "secret", variable.isSecret(), "replace", existing != null),
                    now));
            return null;
        });
        return variable;
    }
}
