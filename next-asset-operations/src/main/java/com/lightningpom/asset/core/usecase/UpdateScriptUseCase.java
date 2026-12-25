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
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.usecase.ScriptConcurrentUpdateException;
import java.time.Instant;
import java.util.UUID;

/**
 * Replaces a script's content, and refuses when another write landed since the caller read it. The refusal
 * is the point: two operators editing one script must not silently overwrite each other, and the chain keeps
 * both attempts rather than only the winner.
 */
public final class UpdateScriptUseCase {

    public static final String ACTION = "script.update";

    private final ScriptStore scripts;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public UpdateScriptUseCase(ScriptStore scripts, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.scripts = scripts;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public Script update(
            Principal caller,
            UUID id,
            String name,
            String description,
            String body,
            ScriptKind kind,
            String defaultArgs,
            Instant expectedUpdatedAt,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_SCRIPTS, caller.tenant());
        Script current = scripts.find(caller.tenant(), id)
                .orElseThrow(() -> new ScriptNotFoundException("no script " + id + " in this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_SCRIPTS, ResourceType.SCRIPT, current.id(), current.createdBy());
        Script next = current.withContent(name, description, body, defaultArgs, kind, now, caller.id());
        boolean[] written = {false};
        unitOfWork.run(() -> {
            written[0] = scripts.update(next, expectedUpdatedAt);
            if (written[0]) {
                audit.append(AuditEvent.of(
                        caller.tenant(),
                        caller.id(),
                        ACTION,
                        AuditTargets.SCRIPT + id,
                        AuditDetails.of(
                                "name",
                                next.name(),
                                "kind",
                                next.kind(),
                                "bodyChars",
                                next.body().length()),
                        now));
            }
        });
        if (!written[0]) {
            throw new ScriptConcurrentUpdateException("script " + id + " changed since it was read");
        }
        return next;
    }
}
