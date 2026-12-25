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
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.core.script.ScriptTriggerNotFoundException;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.UUID;

/**
 * Closes one public door.
 *
 * <p>Revocation is a timestamp, not a delete: the row stays as the evidence that a door existed, and a late
 * delivery that used it answers 401 rather than 404 - the same sentence an unknown token gets, so a closed door
 * cannot be sorted from one that never existed. The answer says whether this call was the one that closed it,
 * which is what lets a console tell "closed" from "already closed" without a second read.
 */
public final class RevokeScriptTriggerUseCase {

    private final ScriptStore scripts;
    private final ScriptTriggerStore triggers;

    public RevokeScriptTriggerUseCase(ScriptStore scripts, ScriptTriggerStore triggers) {
        this.scripts = scripts;
        this.triggers = triggers;
    }

    public Revoked revoke(Principal caller, UUID scriptId, UUID triggerId, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_SCRIPTS, caller.tenant());
        Script script = scripts.find(caller.tenant(), scriptId)
                .orElseThrow(() -> new ScriptNotFoundException("no script " + scriptId + " for this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_SCRIPTS, ResourceType.SCRIPT, script.id(), script.createdBy());

        ScriptTrigger trigger = triggers.find(caller.tenant(), scriptId, triggerId)
                .orElseThrow(() -> new ScriptTriggerNotFoundException(
                        "no trigger " + triggerId + " for script " + scriptId + " in this tenant"));
        boolean revoked = triggers.revoke(caller.tenant(), scriptId, triggerId, now);
        return new Revoked(trigger.id(), revoked);
    }

    public record Revoked(UUID id, boolean revoked) {}
}
