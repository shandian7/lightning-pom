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
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.UUID;

/**
 * The script library as the caller's tenant sees it. Reading a body is granted to the monitoring role too,
 * because a script is platform configuration rather than a customer machine's data — the same reasoning that
 * lets OBSERVER read the command mirror. The body never carries a secret: injection happens at run time.
 */
public final class ListScriptsUseCase {

    private final ScriptStore scripts;

    public ListScriptsUseCase(ScriptStore scripts) {
        this.scripts = scripts;
    }

    /** One page with the scope pushed down; SELF means scripts the caller created. */
    public PageResult<Script> page(Principal caller, String query, PageRequest request) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, Action.READ_SCRIPTS, ResourceType.SCRIPT);
        String needle = query == null || query.isBlank() ? null : query.trim();
        return scripts.page(caller.tenant(), scope, caller.id(), needle, request);
    }

    public Script find(Principal caller, UUID id) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, Action.READ_SCRIPTS, ResourceType.SCRIPT);
        return scripts.find(caller.tenant(), id)
                .filter(script -> scope.allows(script.id(), script.createdBy(), caller.id()))
                .orElseThrow(() -> new ScriptNotFoundException("no script " + id + " in this tenant"));
    }
}
