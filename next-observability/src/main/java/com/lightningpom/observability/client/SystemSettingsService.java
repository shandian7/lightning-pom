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
package com.lightningpom.observability.client;

import com.lightningpom.core.observation.MetricRetention;

/**
 * The deployment's own settings, as the observability service sees them.
 *
 * <p>The settings live in the system-config service. The metric history cleanup reads its two windows
 * through this port on every pass, so changing them does not need a restart.
 */
public interface SystemSettingsService {

    /** The two windows the metric history keeps: the raw samples and the rollup buckets. */
    MetricRetention retention();
}
