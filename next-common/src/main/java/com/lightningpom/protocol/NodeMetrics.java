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
package com.lightningpom.protocol;

import java.time.Instant;

/**
 * One host's resource sample, sent by an agent after the handshake and then periodically.
 *
 * <p>All numbers are the host's, not the platform's: a control plane cannot see a remote machine's CPU from its
 * own process. The frame is advisory and idempotent - a lost sample costs one interval, and a newer sample
 * replaces an older one. An agent that predates the frame simply never sends it; readers must show "no sample"
 * rather than zero.
 *
 * @param sampledAt when the agent read these numbers
 * @param cpuPercent 0..100, or 0 when the platform cannot report it
 * @param load1 one-minute load average, or 0 where unavailable
 * @param load5 five-minute load average, or 0 where unavailable
 * @param load15 fifteen-minute load average, or 0 where unavailable
 * @param memoryTotalBytes host physical memory, or 0 where unavailable
 * @param memoryUsedBytes used physical memory, or 0 where unavailable
 * @param diskTotalBytes filesystem holding the agent data directory, or 0 where unavailable
 * @param diskUsedBytes used bytes on that filesystem, or 0 where unavailable
 * @param processCount processes visible to the agent, or 0 where unavailable
 */
public record NodeMetrics(
        Instant sampledAt,
        double cpuPercent,
        double load1,
        double load5,
        double load15,
        long memoryTotalBytes,
        long memoryUsedBytes,
        long diskTotalBytes,
        long diskUsedBytes,
        int processCount) {

    public NodeMetrics {
        if (sampledAt == null) {
            throw new IllegalArgumentException("a sample needs a time");
        }
        if (cpuPercent < 0 || cpuPercent > 100) {
            throw new IllegalArgumentException("cpuPercent is a percentage, got " + cpuPercent);
        }
        if (load1 < 0 || load5 < 0 || load15 < 0) {
            throw new IllegalArgumentException("load averages cannot be negative");
        }
        if (memoryTotalBytes < 0 || memoryUsedBytes < 0 || diskTotalBytes < 0 || diskUsedBytes < 0) {
            throw new IllegalArgumentException("byte counts cannot be negative");
        }
        if (memoryUsedBytes > memoryTotalBytes || diskUsedBytes > diskTotalBytes) {
            throw new IllegalArgumentException("used bytes cannot exceed total bytes");
        }
        if (processCount < 0) {
            throw new IllegalArgumentException("processCount cannot be negative");
        }
    }
}
