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

import com.lightningpom.core.Uuids;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import com.lightningpom.pipeline.core.usecase.ReceivePipelineHookUseCase;
import java.time.Clock;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public HMAC-SHA256 webhook door for pipeline definitions. */
@RestController
@RequestMapping("/api/v1/pipeline-hooks")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineHookReceiverController {

    private final ReceivePipelineHookUseCase hooks;
    private final Clock clock;

    public PipelineHookReceiverController(ReceivePipelineHookUseCase hooks, Clock clock) {
        this.hooks = hooks;
        this.clock = clock;
    }

    @PostMapping("/{hookId}")
    public ResponseEntity<?> receive(
            @PathVariable String hookId,
            @RequestHeader(name = "X-LightningPom-Timestamp", required = false) String timestamp,
            @RequestHeader(name = "X-LightningPom-Signature", required = false) String signature,
            @RequestHeader(name = "X-LightningPom-Event-Id", required = false) String eventId,
            @RequestBody(required = false) String body) {
        try {
            PipelineStartResult result =
                    hooks.receive(Uuids.repository(hookId), timestamp, signature, eventId, body, clock.instant());
            return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.ACCEPTED)
                    .body(new PipelineHookRunAccepted(result.run().id()));
        } catch (IllegalArgumentException invalidSignature) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new PipelineHookError(invalidSignature.getMessage()));
        }
    }

    public record PipelineHookRunAccepted(UUID id) {}

    public record PipelineHookError(String error) {}
}
