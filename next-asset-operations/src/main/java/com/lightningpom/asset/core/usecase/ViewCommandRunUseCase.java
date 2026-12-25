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

import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.command.CommandRunEvent;
import com.lightningpom.asset.core.command.CommandRunNotFoundException;
import com.lightningpom.asset.core.command.CommandRunSnapshot;
import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * One poll of an asynchronous command run. The row is the answer; the events are the transitions the caller
 * has not seen yet, so a dropped connection resumes at {@code after} instead of replaying.
 *
 * <p>The read is authorized as a command read, not as a dispatch: an observer may see the outcome and the
 * digest, and the run row deliberately carries no argv. A run id that belongs to another machine in the same
 * tenant is a 404, not an empty snapshot, so this route cannot be used to probe for ids.
 */
public final class ViewCommandRunUseCase {

    public static final long MAX_EVENTS = 1_000L;

    private final CommandRunStore runs;

    public ViewCommandRunUseCase(CommandRunStore runs) {
        this.runs = runs;
    }

    public CommandRunSnapshot view(
            Principal caller, TenantId tenant, AgentId agentId, UUID runId, long after, int limit) {
        RoleBasedAuthorizer.require(caller, Action.READ_COMMANDS, tenant);
        RoleBasedAuthorizer.requireRow(caller, Action.READ_COMMANDS, ResourceType.AGENT, tenant, agentId.value(), null);
        validate(after, limit);
        CommandRun run = runs.find(tenant, runId)
                .filter(candidate -> candidate.agent().equals(agentId))
                .orElseThrow(
                        () -> new CommandRunNotFoundException("no command run " + runId + " for agent " + agentId));
        return snapshot(run, after);
    }

    /**
     * The script-scoped read. The route has no agent id in the path; the run row names its script, so a run
     * that belongs to another script is a 404 rather than a second authorization surface.
     */
    public CommandRunSnapshot viewForScript(
            Principal caller, TenantId tenant, UUID scriptId, UUID runId, long after, int limit) {
        RoleBasedAuthorizer.require(caller, Action.READ_COMMANDS, tenant);
        validate(after, limit);
        CommandRun run = runs.find(tenant, runId)
                .filter(candidate -> scriptId.equals(candidate.scriptId()))
                .orElseThrow(
                        () -> new CommandRunNotFoundException("no command run " + runId + " for script " + scriptId));
        // The route names a script, not an agent; the run row names its machine. Re-check the AGENT row
        // after reading it so a custom data scope cannot be bypassed by naming another script in the URL.
        RoleBasedAuthorizer.requireRow(
                caller,
                Action.READ_COMMANDS,
                ResourceType.AGENT,
                tenant,
                run.agent().value(),
                null);
        return snapshot(run, after);
    }

    private static void validate(long after, int limit) {
        if (after < 0) {
            throw new IllegalArgumentException("after must not be negative, got " + after);
        }
        if (limit <= 0 || limit > MAX_EVENTS) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_EVENTS + ", got " + limit);
        }
    }

    private static CommandRunSnapshot snapshot(CommandRun run, long after) {
        List<CommandRunEvent> events = new ArrayList<>();
        for (CommandRunEvent event : events(run)) {
            if (event.sequence() > after) {
                events.add(event);
            }
        }
        return new CommandRunSnapshot(run, events);
    }

    /**
     * The transitions are derived from the row's own timestamps, not stored as a second table: there are at
     * most three, and a second table could disagree with the row. A run that never left the queue has one
     * event; a run that finished has three.
     */
    private static List<CommandRunEvent> events(CommandRun run) {
        List<CommandRunEvent> events = new ArrayList<>();
        events.add(new CommandRunEvent(
                CommandRunEvent.QUEUED_SEQUENCE,
                CommandRunStatus.QUEUED,
                run.createdAt(),
                null,
                null,
                null,
                0,
                null,
                0,
                false,
                false));
        if (run.startedAt() != null) {
            events.add(new CommandRunEvent(
                    CommandRunEvent.DISPATCH_SEQUENCE,
                    CommandRunStatus.RUNNING,
                    run.startedAt(),
                    null,
                    null,
                    null,
                    0,
                    null,
                    0,
                    false,
                    false));
        }
        if (run.finishedAt() != null) {
            events.add(new CommandRunEvent(
                    CommandRunEvent.TERMINAL_SEQUENCE,
                    run.status(),
                    run.finishedAt(),
                    run.exitCode(),
                    run.failureReason(),
                    run.stdoutSha256(),
                    run.stdoutBytes(),
                    run.stderrSha256(),
                    run.stderrBytes(),
                    run.truncated(),
                    run.outputIncomplete()));
        }
        return events;
    }
}
