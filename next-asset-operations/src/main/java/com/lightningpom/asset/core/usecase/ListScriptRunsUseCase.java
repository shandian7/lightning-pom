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

import com.lightningpom.asset.core.script.ScriptRunStore;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.List;
import java.util.UUID;

/**
 * One script's execution history, newest first.
 *
 * <p>The script is read first even though the run rows are keyed by it: that read is what makes another
 * tenant's id answer 404 instead of an empty history, the same shape the library's own reads use. The
 * authorization is {@code READ_SCRIPTS}, so the monitoring role can follow a script's outcome without being
 * able to run anything.
 *
 * <p>The limit is a window, not a promise of completeness: the caller is told how many rows it may read, and a
 * request beyond the ceiling is refused rather than capped. A history that silently returned everything would
 * make the response size a property of how often the script ran, and a capped answer to "give me 5000" is the
 * same lie as an unbounded one - the reader cannot tell what they did not receive.
 */
public final class ListScriptRunsUseCase {

    public static final int DEFAULT_LIMIT = 50;

    /**
     * The ceiling on one history read: {@link PageRequest}'s own, because a window and a page are the same
     * request in two shapes and the platform answers both with one number.
     */
    public static final int MAX_LIMIT = PageRequest.MAX_SIZE;

    private final ScriptStore scripts;
    private final ScriptRunStore runs;

    public ListScriptRunsUseCase(ScriptStore scripts, ScriptRunStore runs) {
        this.scripts = scripts;
        this.runs = runs;
    }

    public List<ScriptRun> list(Principal caller, UUID scriptId, int limit) {
        RoleBasedAuthorizer.require(caller, Action.READ_SCRIPTS, caller.tenant());
        var script = scripts.find(caller.tenant(), scriptId)
                .orElseThrow(() -> new ScriptNotFoundException("no script " + scriptId + " for this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.READ_SCRIPTS, ResourceType.SCRIPT, script.id(), script.createdBy());
        return runs.list(caller.tenant(), scriptId, bounded(limit));
    }

    /**
     * The window the caller asked for. Zero (or less) means the caller named no size and gets the default;
     * a size past the ceiling is refused, never capped.
     */
    private static int bounded(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIMIT;
        }
        if (limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT + ", got " + limit);
        }
        return limit;
    }

    /** One page of the same history; the parent script's row scope gates the whole page. */
    public PageResult<ScriptRun> page(Principal caller, UUID scriptId, PageRequest request) {
        RoleBasedAuthorizer.require(caller, Action.READ_SCRIPTS, caller.tenant());
        var script = scripts.find(caller.tenant(), scriptId)
                .orElseThrow(() -> new ScriptNotFoundException("no script " + scriptId + " for this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.READ_SCRIPTS, ResourceType.SCRIPT, script.id(), script.createdBy());
        return runs.page(caller.tenant(), scriptId, request);
    }
}
