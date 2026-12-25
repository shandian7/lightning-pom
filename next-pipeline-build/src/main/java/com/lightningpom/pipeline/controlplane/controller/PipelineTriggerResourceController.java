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
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import com.lightningpom.pipeline.core.usecase.ManagePipelineTriggersUseCase;
import java.time.Clock;
import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The v2 resource-style trigger routes: patch and delete address one trigger by its own id. */
@RestController
@RequestMapping("/api/v1/pipeline-triggers")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineTriggerResourceController {

    private final ManagePipelineTriggersUseCase triggers;
    private final Clock clock;

    public PipelineTriggerResourceController(ManagePipelineTriggersUseCase triggers, Clock clock) {
        this.triggers = triggers;
        this.clock = clock;
    }

    @PatchMapping("/{triggerId}")
    public PipelineTriggerController.PipelineTriggerView update(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller,
            @PathVariable String triggerId,
            @RequestBody UpdateTrigger body) {
        if (body.expectedUpdatedAtEpochMillis() == null) {
            throw new StageRefInvalidException("expectedUpdatedAtEpochMillis is required for an update");
        }
        return PipelineTriggerController.view(triggers.update(
                caller,
                caller.tenant(),
                Uuids.repository(triggerId),
                body.enabled(),
                body.cronExpression(),
                body.timezone(),
                Instant.ofEpochMilli(body.expectedUpdatedAtEpochMillis()),
                clock.instant()));
    }

    @DeleteMapping("/{triggerId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller, @PathVariable String triggerId) {
        triggers.deleteById(caller, caller.tenant(), Uuids.repository(triggerId), clock.instant());
    }

    public record UpdateTrigger(
            Boolean enabled, String cronExpression, String timezone, Long expectedUpdatedAtEpochMillis) {}
}
