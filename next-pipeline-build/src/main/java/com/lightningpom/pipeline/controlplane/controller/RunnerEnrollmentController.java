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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentPublicKeys;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.enroll.EnrollmentCodeRejectedException;
import com.lightningpom.core.enroll.RegisterRunnerUseCase;
import com.lightningpom.pipeline.core.enroll.EnrollmentCode;
import com.lightningpom.session.SessionPaths;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Where a build runner trades the one-time code for its roster row.
 *
 * <p>The request record's bounds mirror the agent enrollment's on purpose: the same key encoding arrives,
 * the same column bounds hold, and the same body-shaped refusals apply. What differs is the use case behind
 * it, which writes a RUNNER row - the endpoint is what says what kind of machine is joining.
 */
@RestController
@RequestMapping(SessionPaths.RUNNER_ENROLLMENT)
public class RunnerEnrollmentController {

    private final RegisterRunnerUseCase register;

    private final Clock clock;

    public RunnerEnrollmentController(RegisterRunnerUseCase register, Clock clock) {
        this.register = register;
        this.clock = clock;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RunnerEnrolled enroll(@RequestBody RunnerEnrollRequest body) {
        AgentId id = register.register(
                        EnrollmentCode.digestOf(body.code()),
                        AgentPublicKeys.parse(body.publicKey()),
                        body.runnerVersion(),
                        clock.instant())
                .orElseThrow(() -> new EnrollmentCodeRejectedException(
                        "the presented enrollment code is unknown, expired, or already spent"));
        return new RunnerEnrolled(id.toString());
    }

    /** The code arrives as text and never reaches the store that way: only its digest is looked up. */
    public record RunnerEnrollRequest(String code, String publicKey, String runnerVersion) {

        public RunnerEnrollRequest {
            if (code == null || code.isBlank()) {
                throw new IllegalArgumentException("code is required");
            }
            if (publicKey == null || publicKey.isBlank()) {
                throw new IllegalArgumentException("publicKey is required");
            }
            if (runnerVersion == null || runnerVersion.isBlank()) {
                throw new IllegalArgumentException("runnerVersion is required");
            }
            if (runnerVersion.length() > AgentRecord.MAX_VERSION_CHARS) {
                throw new IllegalArgumentException("runnerVersion must be at most " + AgentRecord.MAX_VERSION_CHARS
                        + " characters, got " + runnerVersion.length());
            }
        }
    }

    public record RunnerEnrolled(String runnerId) {}
}
