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
package com.lightningpom.ai.client;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.observation.MetricStep;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.Map;

/**
 * The agent's metric history, as the observability service owns it.
 */
public interface McpMetricsClient {

    /** The metric points of one agent over a window, at the requested step. */
    Map<String, Object> readHistory(
            Principal caller, TenantId tenant, AgentId agentId, Instant from, Instant to, MetricStep step, Instant now);
}
