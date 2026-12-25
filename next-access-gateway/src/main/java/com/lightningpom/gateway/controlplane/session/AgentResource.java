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
package com.lightningpom.gateway.controlplane.session;

import java.time.Instant;
import java.util.UUID;

/**
 * One agent's latest resource reading, as the live sessions report it.
 *
 * <p>The numbers are the ones a sample carries: the CPU percentage, the memory and disk shares, the load and
 * the process count. An agent with no sample is absent from the list rather than present with zeroes, because
 * "no reading" and "a reading of zero" are different facts.
 */
public record AgentResource(
        UUID agentId,
        Instant sampledAt,
        double cpuPercent,
        double memoryUsedRatio,
        double diskUsedRatio,
        double load1,
        int processCount) {

    public AgentResource {
        if (agentId == null || sampledAt == null) {
            throw new IllegalArgumentException("a sample needs an agent and a time");
        }
        if (cpuPercent < 0 || memoryUsedRatio < 0 || diskUsedRatio < 0 || load1 < 0) {
            throw new IllegalArgumentException("resource numbers cannot be negative");
        }
    }
}
