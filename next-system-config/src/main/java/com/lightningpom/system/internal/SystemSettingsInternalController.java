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
package com.lightningpom.system.internal;

import com.lightningpom.core.observation.MetricRetention;
import com.lightningpom.system.controlplane.application.SystemSettingsService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The metric retention windows, for the service that cleans up on them.
 *
 * <p>The settings belong to this process; a cleanup pass elsewhere asks rather than reading the table, so the
 * window it acts on is always the one an operator set here. Durations cross as milliseconds because a JSON reader
 * has no platform duration type.
 */
@RestController
@RequestMapping("/internal/system-settings")
public class SystemSettingsInternalController {

    private final SystemSettingsService settings;

    public SystemSettingsInternalController(SystemSettingsService settings) {
        this.settings = settings;
    }

    @PostMapping("/retention")
    public RetentionView retention() {
        MetricRetention retention = settings.retention();
        return new RetentionView(retention.raw().toMillis(), retention.rollup().toMillis());
    }

    public record RetentionView(long rawMillis, long rollupMillis) {}
}
