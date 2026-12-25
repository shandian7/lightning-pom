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

import com.lightningpom.pipeline.core.usecase.RunBuildTriggerUseCase;
import com.lightningpom.platform.controlplane.controller.BearerHeader;
import java.time.Clock;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public door a CI job calls (P2#17): {@code POST /api/v1/build-triggers/run} with an Authorization bearer
 * token. No session, no CSRF, and no body - the token names exactly one build configuration, so a leaked token
 * can start that one build and nothing else.
 *
 * <p>The answer is 202 with the run id, the same shape a manual start gives: accepted, not finished. Polling
 * stays on the authenticated route, because the token has no read reach.
 */
@RestController
@RequestMapping("/api/v1/build-triggers")
public class BuildTriggerReceiverController {

    private final RunBuildTriggerUseCase run;
    private final Clock clock;

    public BuildTriggerReceiverController(RunBuildTriggerUseCase run, Clock clock) {
        this.run = run;
        this.clock = clock;
    }

    @PostMapping("/run")
    public ResponseEntity<BuildTriggerAccepted> run(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        var started = run.run(BearerHeader.token(authorization), clock.instant());
        return ResponseEntity.accepted()
                .body(new BuildTriggerAccepted(started.id().toString()));
    }

    /** The one id a CI job needs: enough to correlate its own logs with the console. */
    public record BuildTriggerAccepted(String runId) {}
}
