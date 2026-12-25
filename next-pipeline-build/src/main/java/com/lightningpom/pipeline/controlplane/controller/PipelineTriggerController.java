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
import com.lightningpom.pipeline.core.pipeline.PipelineTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerKind;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import com.lightningpom.pipeline.core.usecase.ManagePipelineTriggersUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Cron and webhook configuration for one pipeline definition. */
@RestController
@RequestMapping("/api/v1/pipelines/{id}/triggers")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineTriggerController {

    private final ManagePipelineTriggersUseCase triggers;
    private final Clock clock;

    public PipelineTriggerController(ManagePipelineTriggersUseCase triggers, Clock clock) {
        this.triggers = triggers;
        this.clock = clock;
    }

    @GetMapping
    public List<PipelineTriggerView> list(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller, @PathVariable String id) {
        return triggers.view(caller, caller.tenant(), Uuids.repository(id)).stream()
                .map(PipelineTriggerController::view)
                .toList();
    }

    @PostMapping
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public PipelineTriggerConfigurationView create(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller,
            @PathVariable String id,
            @RequestBody CreateTrigger body) {
        if (body.kind() == null) {
            throw new StageRefInvalidException("kind is required");
        }
        return configuration(triggers.create(
                caller,
                caller.tenant(),
                Uuids.repository(id),
                body.kind(),
                body.cronExpression(),
                body.timezone(),
                body.enabled(),
                body.minIntervalSeconds(),
                clock.instant()));
    }

    @PutMapping("/cron")
    public PipelineTriggerConfigurationView cron(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller,
            @PathVariable String id,
            @RequestBody SaveCronTrigger body) {
        return configuration(triggers.cron(
                caller,
                caller.tenant(),
                Uuids.repository(id),
                body.cronExpression(),
                body.timezone(),
                body.enabled() == null || body.enabled(),
                body.minIntervalSeconds() == null ? 0 : body.minIntervalSeconds(),
                clock.instant()));
    }

    @DeleteMapping("/cron")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void deleteCron(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller, @PathVariable String id) {
        triggers.delete(caller, caller.tenant(), Uuids.repository(id), PipelineTriggerKind.CRON, clock.instant());
    }

    @PutMapping("/hook")
    public PipelineTriggerConfigurationView hook(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller,
            @PathVariable String id,
            @RequestBody SaveHookTrigger body) {
        return configuration(triggers.hook(
                caller,
                caller.tenant(),
                Uuids.repository(id),
                body.enabled() == null || body.enabled(),
                body.minIntervalSeconds() == null ? 0 : body.minIntervalSeconds(),
                clock.instant()));
    }

    @PostMapping("/hook/rotate-secret")
    public PipelineTriggerConfigurationView rotate(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller, @PathVariable String id) {
        return configuration(triggers.rotateHook(caller, caller.tenant(), Uuids.repository(id), clock.instant()));
    }

    @DeleteMapping("/hook")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void deleteHook(
            @AuthenticationPrincipal com.lightningpom.core.security.Principal caller, @PathVariable String id) {
        triggers.delete(caller, caller.tenant(), Uuids.repository(id), PipelineTriggerKind.HOOK, clock.instant());
    }

    private static PipelineTriggerConfigurationView configuration(
            ManagePipelineTriggersUseCase.TriggerConfiguration input) {
        return new PipelineTriggerConfigurationView(view(input.trigger()), input.secret());
    }

    static PipelineTriggerView view(PipelineTrigger trigger) {
        return new PipelineTriggerView(
                trigger.id(),
                trigger.definitionId(),
                trigger.kind(),
                trigger.cronExpression(),
                trigger.timezone(),
                trigger.enabled(),
                millis(trigger.nextFireAt()),
                millis(trigger.lastFiredAt()),
                millis(trigger.lastMissedAt()),
                trigger.minIntervalSeconds(),
                millis(trigger.updatedAt()),
                trigger.secret() != null);
    }

    private static Long millis(Instant at) {
        return at == null ? null : at.toEpochMilli();
    }

    public record SaveCronTrigger(
            String cronExpression, String timezone, Boolean enabled, Integer minIntervalSeconds) {}

    public record SaveHookTrigger(Boolean enabled, Integer minIntervalSeconds) {}

    public record CreateTrigger(
            PipelineTriggerKind kind,
            String cronExpression,
            String timezone,
            Boolean enabled,
            Integer minIntervalSeconds) {}

    public record PipelineTriggerView(
            UUID id,
            UUID definitionId,
            PipelineTriggerKind kind,
            String cronExpression,
            String timezone,
            boolean enabled,
            Long nextFireAtEpochMillis,
            Long lastFiredAtEpochMillis,
            Long lastMissedAtEpochMillis,
            int minIntervalSeconds,
            Long updatedAtEpochMillis,
            boolean secretConfigured) {}

    public record PipelineTriggerConfigurationView(PipelineTriggerView trigger, String secret) {}
}
