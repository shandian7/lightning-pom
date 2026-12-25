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
package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.pipeline.core.usecase.RunScriptTriggerUseCase;
import com.lightningpom.platform.controlplane.controller.BearerHeader;
import java.time.Clock;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public door into a stored script. It has no session: the caller proves itself with the trigger's
 * own token, and the row that token resolves to names the script, the machine and the fixed parameters.
 *
 * <p>The route body carries nothing. A caller cannot choose a target or a variable, so a leaked token can start
 * exactly one script on exactly one machine - never an arbitrary command. That is the difference between this
 * door and the interactive run route, and it is why the body is ignored rather than merged.
 *
 * <p>The answer is 202 with the run id, the same shape a manual start gives: the platform has accepted the
 * request and the machine has not finished. Polling stays on the authenticated route, because the token has no
 * read reach.
 */
@RestController
@RequestMapping("/api/v1/script-triggers")
public class ScriptTriggerReceiverController {

    private final RunScriptTriggerUseCase run;

    private final Clock clock;

    public ScriptTriggerReceiverController(RunScriptTriggerUseCase run, Clock clock) {
        this.run = run;
        this.clock = clock;
    }

    @PostMapping("/run")
    public ResponseEntity<TriggerAccepted> run(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        var triggered = run.run(BearerHeader.token(authorization), clock.instant());
        return ResponseEntity.accepted()
                .body(new TriggerAccepted(
                        triggered.scriptId().toString(),
                        triggered.agentId().toString(),
                        triggered.runId().toString()));
    }

    /** The same three ids a manual start leads with, under a name the contract can key distinctly. */
    public record TriggerAccepted(String scriptId, String agentId, String runId) {}
}
