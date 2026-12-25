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
import com.lightningpom.asset.core.script.ScriptTriggerVariables;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.script.ScriptTriggerTokens;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Mints one public door into a stored script.
 *
 * <p>Two things are frozen here on purpose: the machine and the parameter set. The public route accepts a token
 * and nothing else, so a leaked token can start this one script on this one machine with these values - not an
 * arbitrary command on an arbitrary host. That is also why there is no {@code secretRefs} field: a fixed
 * parameter set is plaintext by definition, and a caller that could name an asset would have turned the door
 * back into the interactive route without its session.
 *
 * <p>The plaintext token is returned with the created row and never again. The row holds its SHA-256 and an
 * eight-character prefix, so the list screen can identify a trigger without being able to use one.
 *
 * <p>Creating or revoking a trigger is not written to the audit chain in this slice: the design names one new
 * verb, {@code script.trigger}, and it belongs to a run. The omission is recorded in the milestone's ledger
 * rather than papered over with a borrowed verb.
 */
public final class CreateScriptTriggerUseCase {

    /** The default rate limit when the request omits one: one run a minute is safe for a CI door. */
    public static final int DEFAULT_MIN_INTERVAL_SECONDS = 60;

    private final ScriptStore scripts;
    private final ScriptTriggerStore triggers;
    private final AgentStore agents;

    public CreateScriptTriggerUseCase(ScriptStore scripts, ScriptTriggerStore triggers, AgentStore agents) {
        this.scripts = scripts;
        this.triggers = triggers;
        this.agents = agents;
    }

    public Created create(
            Principal caller,
            UUID scriptId,
            String name,
            AgentId agentId,
            Map<String, String> variables,
            Integer minIntervalSeconds,
            Instant expiresAt,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_SCRIPTS, caller.tenant());
        Script script = scripts.find(caller.tenant(), scriptId)
                .orElseThrow(() -> new ScriptNotFoundException("no script " + scriptId + " for this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_SCRIPTS, ResourceType.SCRIPT, script.id(), script.createdBy());

        agents.findById(caller.tenant(), agentId)
                .orElseThrow(() -> new IllegalArgumentException("no such agent in this tenant"));
        if (expiresAt != null && !expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("expiresAt must be in the future");
        }

        String token = ScriptTriggerTokens.mint();
        ScriptTrigger trigger = new ScriptTrigger(
                UUID.randomUUID(),
                caller.tenant(),
                scriptId,
                name,
                ScriptTriggerTokens.digest(token),
                ScriptTriggerTokens.prefix(token),
                agentId,
                ScriptTriggerVariables.validated(variables),
                minIntervalSeconds == null ? DEFAULT_MIN_INTERVAL_SECONDS : minIntervalSeconds,
                expiresAt,
                null,
                null,
                now,
                caller.id());
        triggers.create(trigger);
        return new Created(trigger, token);
    }

    /** The one time the plaintext exists outside the caller's own CI configuration. */
    public record Created(ScriptTrigger trigger, String token) {}
}
