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

import com.lightningpom.core.build.BuildTrigger;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.usecase.CreateBuildTriggerUseCase;
import com.lightningpom.pipeline.core.usecase.ListBuildTriggersUseCase;
import com.lightningpom.pipeline.core.usecase.RevokeBuildTriggerUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The console's half of the bearer-token build trigger (P2#17): create (token shown once), list (prefix and
 * state only) and revoke. The door itself is {@link BuildTriggerReceiverController}, which has no session.
 *
 * <p>Times are epoch milliseconds like every other view since the audit-remediation batch; the token never
 * appears in a read.
 */
@RestController
@RequestMapping("/api/v1/build-configs/{configId}/triggers")
public class BuildTriggerController {

    private final CreateBuildTriggerUseCase create;
    private final ListBuildTriggersUseCase list;
    private final RevokeBuildTriggerUseCase revoke;
    private final Clock clock;

    public BuildTriggerController(
            CreateBuildTriggerUseCase create,
            ListBuildTriggersUseCase list,
            RevokeBuildTriggerUseCase revoke,
            Clock clock) {
        this.create = create;
        this.list = list;
        this.revoke = revoke;
        this.clock = clock;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BuildTriggerCreatedView create(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String configId,
            @RequestBody CreateBuildTriggerBody body) {
        var created = create.create(
                caller,
                UUID.fromString(configId),
                body.name(),
                body.minIntervalSeconds(),
                body.expiresInSeconds(),
                clock.instant());
        return new BuildTriggerCreatedView(BuildTriggerView.of(created.trigger(), clock.instant()), created.token());
    }

    @GetMapping
    public List<BuildTriggerView> list(@AuthenticationPrincipal Principal caller, @PathVariable String configId) {
        Instant now = clock.instant();
        return list.list(caller, caller.tenant(), UUID.fromString(configId)).stream()
                .map(trigger -> BuildTriggerView.of(trigger, now))
                .toList();
    }

    @DeleteMapping("/{triggerId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(
            @AuthenticationPrincipal Principal caller, @PathVariable String configId, @PathVariable String triggerId) {
        revoke.revoke(caller, caller.tenant(), UUID.fromString(configId), UUID.fromString(triggerId), clock.instant());
    }

    /** The token is in the answer exactly once; a list read never carries it. */
    public record CreateBuildTriggerBody(String name, Integer minIntervalSeconds, Long expiresInSeconds) {}

    public record BuildTriggerCreatedView(BuildTriggerView trigger, String token) {}

    public record BuildTriggerView(
            String id,
            String name,
            String tokenPrefix,
            int minIntervalSeconds,
            String state,
            Long expiresAtEpochMillis,
            Long revokedAtEpochMillis,
            Long lastUsedAtEpochMillis,
            long createdAtEpochMillis,
            String createdBy) {

        static BuildTriggerView of(BuildTrigger trigger, Instant now) {
            return new BuildTriggerView(
                    trigger.id().toString(),
                    trigger.name(),
                    trigger.tokenPrefix(),
                    trigger.minIntervalSeconds(),
                    trigger.stateAt(now).name(),
                    trigger.expiresAt().toEpochMilli(),
                    trigger.revokedAt() == null ? null : trigger.revokedAt().toEpochMilli(),
                    trigger.lastUsedAt() == null ? null : trigger.lastUsedAt().toEpochMilli(),
                    trigger.createdAt().toEpochMilli(),
                    trigger.createdBy());
        }
    }
}
