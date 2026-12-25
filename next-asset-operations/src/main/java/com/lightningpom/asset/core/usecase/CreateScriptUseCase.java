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
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.UUID;

/**
 * Records a script for the caller's tenant, with the audit event in the same transaction as the row.
 *
 * <p>The body is stored as written. Expansion and secret injection happen at run time, so what is stored is
 * what an operator reviewed — not a half-rendered template whose meaning depends on values nobody kept.
 */
public final class CreateScriptUseCase {

    public static final String ACTION = "script.create";

    private final ScriptStore scripts;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public CreateScriptUseCase(ScriptStore scripts, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.scripts = scripts;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public Script create(
            Principal caller,
            String name,
            String description,
            String body,
            ScriptKind kind,
            String defaultArgs,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_SCRIPTS, caller.tenant());
        Script script = new Script(
                UUID.randomUUID(),
                caller.tenant(),
                name,
                description,
                body,
                defaultArgs,
                now,
                caller.id(),
                now,
                caller.id(),
                kind);
        unitOfWork.run(() -> {
            scripts.create(script);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.SCRIPT + script.id(),
                    AuditDetails.of(
                            "name",
                            script.name(),
                            "kind",
                            script.kind(),
                            "bodyChars",
                            script.body().length()),
                    now));
        });
        return script;
    }
}
