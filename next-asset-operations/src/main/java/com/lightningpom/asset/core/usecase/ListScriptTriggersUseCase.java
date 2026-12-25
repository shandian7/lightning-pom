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
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.UUID;

/**
 * One script's public doors, newest naming first.
 *
 * <p>The read is gated by the same action that creates a trigger, not by {@code READ_SCRIPTS}: a prefix is
 * credential metadata, and the monitoring role is defined as reading the platform's own records rather than the
 * keys to its doors. The parent script's row scope gates the page for the same reason
 * {@code ListScriptRunsUseCase} does.
 */
public final class ListScriptTriggersUseCase {

    private final ScriptStore scripts;
    private final ScriptTriggerStore triggers;

    public ListScriptTriggersUseCase(ScriptStore scripts, ScriptTriggerStore triggers) {
        this.scripts = scripts;
        this.triggers = triggers;
    }

    public PageResult<ScriptTrigger> page(Principal caller, UUID scriptId, PageRequest request) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_SCRIPTS, caller.tenant());
        Script script = scripts.find(caller.tenant(), scriptId)
                .orElseThrow(() -> new ScriptNotFoundException("no script " + scriptId + " for this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_SCRIPTS, ResourceType.SCRIPT, script.id(), script.createdBy());
        return triggers.page(caller.tenant(), scriptId, request);
    }
}
