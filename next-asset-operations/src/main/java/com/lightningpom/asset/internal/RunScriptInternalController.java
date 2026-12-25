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
package com.lightningpom.asset.internal;

import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.usecase.RunScriptUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ScriptRunOutcome;
import com.lightningpom.platform.controlplane.security.InternalCallers;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Running a stored script on a machine, as another service asks for it.
 *
 * <p>The script library and the command channel both live here, so this is the side that runs: the caller
 * names the script, the machine and the values, and this service expands the body, opens the credentials and
 * dispatches.
 *
 * <p>The tracked start answers with both persistent identities, because an orchestrator that links a stage
 * to its run and cancels it later needs the script run's id as well as the command run's. The terminal hook
 * and the output sink a caller may hold in one process have no meaning across a call, so the tracked start
 * here observes the run through the command-run rows instead.
 */
@RestController
@RequestMapping("/internal/run-script-use-case")
public class RunScriptInternalController {

    private final RunScriptUseCase scripts;

    public RunScriptInternalController(RunScriptUseCase scripts) {
        this.scripts = scripts;
    }

    /** Runs the script and waits for it. */
    @PostMapping("/run")
    public ScriptRunOutcome run(@RequestHeader HttpHeaders headers, @RequestBody InternalApi.RunScriptRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID scriptId = InternalCallers.uuid(request.scriptId(), "scriptId");
        AgentId agentId = AgentId.parse(request.agentId());
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        return InternalCallers.authorized(
                caller,
                () -> scripts.run(
                        caller,
                        scriptId,
                        agentId,
                        request.variables(),
                        request.secretRefs(),
                        request.timeoutMillis(),
                        now));
    }

    /** Starts the script without waiting for it; the run row is written before this answers. */
    @PostMapping("/start")
    public InternalApi.CommandRunSummary start(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.RunScriptRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID scriptId = InternalCallers.uuid(request.scriptId(), "scriptId");
        AgentId agentId = AgentId.parse(request.agentId());
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        CommandRun run = InternalCallers.authorized(
                caller,
                () -> scripts.start(
                        caller,
                        scriptId,
                        agentId,
                        request.variables(),
                        request.secretRefs(),
                        request.timeoutMillis(),
                        now));
        return InternalApi.CommandRunSummary.of(run);
    }

    /** Starts the script and answers with both identities, so the caller can link and cancel it. */
    @PostMapping("/start-tracked")
    public InternalApi.TrackedScriptRun startTracked(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.StartTrackedScriptRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID scriptId = InternalCallers.uuid(request.scriptId(), "scriptId");
        AgentId agentId = AgentId.parse(request.agentId());
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        RunScriptUseCase.AsyncScriptRun started = InternalCallers.authorized(
                caller,
                () -> scripts.startTracked(
                        caller,
                        scriptId,
                        agentId,
                        request.variables(),
                        request.secretRefs(),
                        request.timeoutMillis(),
                        request.environment(),
                        now,
                        null,
                        null));
        return new InternalApi.TrackedScriptRun(
                started.scriptRunId(), InternalApi.CommandRunSummary.of(started.commandRun()));
    }
}
