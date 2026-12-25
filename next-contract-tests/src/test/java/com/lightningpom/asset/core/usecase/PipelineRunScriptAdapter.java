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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.port.CommandOutputSink;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ScriptRunOutcome;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Presents the asset-operations script runner through the narrow port the pipeline service reads. The split
 * moved {@code RunScriptTriggerUseCase} into pipeline; it asks asset to run a script through this port. The
 * outcome type is shared, but the command-run row is projected into the pipeline service's read-only shape.
 */
public final class PipelineRunScriptAdapter implements com.lightningpom.pipeline.client.RunScriptUseCase {

    private final com.lightningpom.asset.core.usecase.RunScriptUseCase delegate;

    public PipelineRunScriptAdapter(com.lightningpom.asset.core.usecase.RunScriptUseCase delegate) {
        this.delegate = delegate;
    }

    @Override
    public ScriptRunOutcome run(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Instant now) {
        return delegate.run(caller, scriptId, agentId, variables, secretRefs, timeoutMillis, now);
    }

    @Override
    public com.lightningpom.pipeline.client.CommandRun start(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Instant now) {
        return project(delegate.start(caller, scriptId, agentId, variables, secretRefs, timeoutMillis, now));
    }

    @Override
    public AsyncScriptRun startTracked(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Map<String, String> environment,
            Instant now,
            Runnable onTerminal,
            CommandOutputSink outputSink) {
        com.lightningpom.asset.core.usecase.RunScriptUseCase.AsyncScriptRun tracked = delegate.startTracked(
                caller,
                scriptId,
                agentId,
                variables,
                secretRefs,
                timeoutMillis,
                environment,
                now,
                onTerminal,
                outputSink);
        return new AsyncScriptRun(tracked.scriptRunId(), project(tracked.commandRun()));
    }

    private static com.lightningpom.pipeline.client.CommandRun project(
            com.lightningpom.asset.core.command.CommandRun run) {
        return new com.lightningpom.pipeline.client.CommandRun(
                run.id(),
                run.commandId(),
                run.status(),
                run.failureReason(),
                run.exitCode(),
                run.stdoutBytes(),
                run.stderrBytes());
    }
}
