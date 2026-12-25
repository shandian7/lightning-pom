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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.UUID;

/**
 * Removes a script. The row goes; the chain keeps the deletion and every earlier version's event, which is
 * the same rule revocation follows for machines — evidence outlives the thing it is about.
 *
 * <p>The script's triggers go with it in the same transaction, and they are revoked rather than deleted: a
 * trigger left open would still spend its rate-limit window on a run that cannot start once the script is gone,
 * while a deleted row would erase the fact that the door ever existed. Revoked, the public route answers the
 * clean refusal and the row stays as evidence, which is the choice trigger revocation has always made.
 */
public final class DeleteScriptUseCase {

    public static final String ACTION = "script.delete";

    private final ScriptStore scripts;
    private final ScriptTriggerStore triggers;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public DeleteScriptUseCase(
            ScriptStore scripts, ScriptTriggerStore triggers, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.scripts = scripts;
        this.triggers = triggers;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public boolean delete(Principal caller, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_SCRIPTS, caller.tenant());
        var found = scripts.find(caller.tenant(), id);
        if (found.isEmpty()) {
            return false;
        }
        Script current = found.get();
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_SCRIPTS, ResourceType.SCRIPT, current.id(), current.createdBy());
        boolean[] deleted = {false};
        unitOfWork.run(() -> {
            deleted[0] = scripts.delete(caller.tenant(), id);
            if (deleted[0]) {
                int closed = triggers.revokeAllForScript(caller.tenant(), id, now);
                audit.append(AuditEvent.of(
                        caller.tenant(),
                        caller.id(),
                        ACTION,
                        AuditTargets.SCRIPT + id,
                        AuditDetails.of("outcome", "deleted", "count", closed),
                        now));
            }
        });
        return deleted[0];
    }
}
