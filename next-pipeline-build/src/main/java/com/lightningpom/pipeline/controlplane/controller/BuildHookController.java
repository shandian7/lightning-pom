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
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.usecase.ConfigureBuildHookUseCase;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The operator's side of a webhook door: set (or rotate) its secret, or clear it. Neither answer carries the
 * secret back - once it is sealed, the plaintext exists only in the caller's own password manager.
 */
@RestController
@RequestMapping("/api/v1/build-configs/{configId}/hook")
public class BuildHookController {

    private final ConfigureBuildHookUseCase hooks;
    private final Clock clock;

    public BuildHookController(ConfigureBuildHookUseCase hooks, Clock clock) {
        this.hooks = hooks;
        this.clock = clock;
    }

    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void set(
            @AuthenticationPrincipal Principal caller, @PathVariable String configId, @RequestBody SecretBody body) {
        hooks.set(
                caller,
                caller.tenant(),
                Uuids.repository(configId),
                body == null ? null : body.secret(),
                clock.instant());
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clear(@AuthenticationPrincipal Principal caller, @PathVariable String configId) {
        hooks.clear(caller, caller.tenant(), Uuids.repository(configId), clock.instant());
    }

    public record SecretBody(String secret) {}
}
