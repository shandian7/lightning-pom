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
import com.lightningpom.core.enroll.RegisterAgentUseCase;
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
 * The one request a machine can make before it is anybody.
 *
 * <p>Everything else on this control plane is authorized by a session or by an agent's signed key, and a brand-new
 * machine has neither. Its credential is the one-time code, and the only thing that code is good for is this
 * exchange: it buys an agent row, in the tenant that row names, and it is spent doing it. The tenant is never a
 * parameter — a caller who could say which tenant it was enrolling into would be choosing somebody else's
 * tenant, which is the reason {@code RegisterAgentUseCase} reads it out of the redeemed record instead.
 *
 * <p>Why this endpoint exists at all: the registration use case had been written, tested and wired as a bean for
 * two slices, and nothing in the delivered product called it. Contract tests enrolled their agents by invoking
 * the use case in-process, which is why "a machine joins a tenant" looked end-to-end while the shipped
 * agent could not actually do it. A layer with no caller is not a feature.
 */
@RestController
@RequestMapping(SessionPaths.AGENT_ENROLLMENT)
public class AgentEnrollmentController {

    private final RegisterAgentUseCase register;
    private final Clock clock;

    public AgentEnrollmentController(RegisterAgentUseCase register, Clock clock) {
        this.register = register;
        this.clock = clock;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Enrolled enroll(@RequestBody EnrollRequest body) {
        AgentId id = register.register(
                        EnrollmentCode.digestOf(body.code()),
                        AgentPublicKeys.parse(body.publicKey()),
                        body.agentVersion(),
                        clock.instant())
                .orElseThrow(() -> new EnrollmentCodeRejectedException(
                        "the presented enrollment code is unknown, expired, or already spent"));
        return new Enrolled(id.toString());
    }

    /**
     * The code arrives as text and never reaches the store that way: only its digest is looked up, so a
     * database dump cannot be replayed as a code.
     */
    public record EnrollRequest(String code, String publicKey, String agentVersion) {

        public EnrollRequest {
            if (code == null || code.isBlank()) {
                throw new IllegalArgumentException("code is required");
            }
            if (publicKey == null || publicKey.isBlank()) {
                throw new IllegalArgumentException("publicKey is required");
            }
            if (agentVersion == null || agentVersion.isBlank()) {
                throw new IllegalArgumentException("agentVersion is required");
            }
            if (agentVersion.length() > AgentRecord.MAX_VERSION_CHARS) {
                // VARCHAR(32). Without this bound the roster insert itself is refused on MySQL, so a machine
                // describing itself at length met a 500 and a code left unspent behind an exception nobody
                // mapped. Measured here, and worth knowing: the caller does NOT see this sentence - a throw
                // from inside the @RequestBody record is wrapped by the converter, and the advice answers
                // "request body could not be read". The status is the fix; naming the field is a separate
                // gap recorded in the delivery record (it applies to every refusal in this record, including the
                // publicKey one that shipped first).
                throw new IllegalArgumentException("agentVersion must be at most " + AgentRecord.MAX_VERSION_CHARS
                        + " characters, got " + agentVersion.length());
            }
        }
    }

    public record Enrolled(String agentId) {}
}
