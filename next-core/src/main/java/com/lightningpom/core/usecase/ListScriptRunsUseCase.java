package com.lightningpom.core.usecase;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptRunStore;
import com.lightningpom.core.script.ScriptStore;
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
 * <p>The limit is a window, not a promise of completeness: the caller is told how many rows it may read, and
 * a request beyond the ceiling is clamped rather than refused. A history that silently returned everything
 * would make the response size a property of how often the script ran.
 */
public final class ListScriptRunsUseCase {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 200;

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
        int bounded = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        return runs.list(caller.tenant(), scriptId, bounded);
    }

    /** One page of the same history (D2); the parent script's row scope gates the whole page. */
    public PageResult<ScriptRun> page(Principal caller, UUID scriptId, PageRequest request) {
        RoleBasedAuthorizer.require(caller, Action.READ_SCRIPTS, caller.tenant());
        var script = scripts.find(caller.tenant(), scriptId)
                .orElseThrow(() -> new ScriptNotFoundException("no script " + scriptId + " for this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.READ_SCRIPTS, ResourceType.SCRIPT, script.id(), script.createdBy());
        return runs.page(caller.tenant(), scriptId, request);
    }
}
