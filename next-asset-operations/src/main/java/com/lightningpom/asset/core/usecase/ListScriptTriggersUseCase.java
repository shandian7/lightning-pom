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
 * One script's public doors, newest naming first (M15-4).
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
