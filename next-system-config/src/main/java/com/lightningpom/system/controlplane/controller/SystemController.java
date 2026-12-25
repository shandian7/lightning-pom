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
package com.lightningpom.system.controlplane.controller;

import com.lightningpom.core.security.Principal;
import com.lightningpom.system.controlplane.application.SystemSettingsService;
import java.time.Clock;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Read-only installation identity and the typed platform settings. Platform-admin only. */
@RestController
@RequestMapping(path = "/api/v1/system")
public class SystemController {

    private final SystemSettingsService settings;

    private final Clock clock;

    public SystemController(SystemSettingsService settings, Clock clock) {
        this.settings = settings;
        this.clock = clock;
    }

    @GetMapping(path = "/info")
    public SystemSettingsService.Info info() {
        return settings.info();
    }

    @GetMapping(path = "/config")
    public Map<String, String> config() {
        return settings.config();
    }

    @PutMapping(path = "/config")
    public Map<String, String> update(@AuthenticationPrincipal Principal caller, @RequestBody UpdateConfigBody body) {
        return settings.update(caller.id(), body.values(), clock.instant());
    }

    public record UpdateConfigBody(Map<String, String> values) {}
}
