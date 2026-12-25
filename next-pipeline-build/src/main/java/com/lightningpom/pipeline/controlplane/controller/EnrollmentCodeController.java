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

import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.enroll.EnrollmentCode;
import com.lightningpom.pipeline.core.usecase.CreateEnrollmentCodeUseCase;
import java.time.Clock;
import java.time.Duration;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Mints one-shot enrollment codes. The secret appears in this response and nowhere else: it is stored
 * as a digest, so a database read cannot hand out a live credential.
 */
@RestController
@RequestMapping("/api/v1/enrollment-codes")
public class EnrollmentCodeController {

    private static final Duration MAX_TTL = Duration.ofHours(1);

    private final CreateEnrollmentCodeUseCase create;
    private final Clock clock;

    public EnrollmentCodeController(CreateEnrollmentCodeUseCase create, Clock clock) {
        this.create = create;
        this.clock = clock;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public EnrollmentCodeCreated create(
            @AuthenticationPrincipal Principal caller, @RequestBody CreateEnrollmentCodeRequest body) {
        Duration ttl = body.ttl();
        if (ttl.isZero() || ttl.isNegative() || ttl.compareTo(MAX_TTL) > 0) {
            throw new IllegalArgumentException("ttlSeconds must be between 1 and " + MAX_TTL.toSeconds());
        }

        EnrollmentCode code = create.create(caller, body.agentName(), ttl, clock.instant());
        return new EnrollmentCodeCreated(code.secret(), code.expiresAt().toEpochMilli());
    }

    public record CreateEnrollmentCodeRequest(String agentName, long ttlSeconds) {

        public CreateEnrollmentCodeRequest {
            if (agentName == null || agentName.isBlank()) {
                throw new IllegalArgumentException("agentName is required");
            }
        }

        Duration ttl() {
            return Duration.ofSeconds(ttlSeconds);
        }
    }

    public record EnrollmentCodeCreated(String code, long expiresAtEpochMillis) {}
}
