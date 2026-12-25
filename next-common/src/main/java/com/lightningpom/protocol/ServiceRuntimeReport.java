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

import java.util.List;
import java.util.Objects;

/**
 * Frame 74: what the supervisor last observed. Crash timestamps are epoch milliseconds, newest last and bounded;
 * the control plane mirrors them but the agent keeps the sliding window that decides FAILED.
 */
public record ServiceRuntimeReport(
        String serviceId,
        String agentId,
        ServiceDesiredState desiredState,
        ServiceActualState actualState,
        Long pid,
        Integer exitCode,
        int restartCount,
        List<Long> crashTimestamps,
        String lastError,
        long reportedAtEpochMillis,
        long version,
        ServiceHealth health,
        String probeError) {

    public static final int MAX_CRASH_TIMESTAMPS = 20;
    public static final int MAX_LAST_ERROR_CHARS = 512;

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    public ServiceRuntimeReport {
        requireUuid(serviceId, "serviceId");
        requireUuid(agentId, "agentId");
        Objects.requireNonNull(desiredState, "desiredState");
        Objects.requireNonNull(actualState, "actualState");
        if (pid != null && pid < 1) {
            throw new IllegalArgumentException("pid must be positive when present");
        }
        if (restartCount < 0) {
            throw new IllegalArgumentException("restartCount cannot be negative");
        }
        crashTimestamps = crashTimestamps == null ? List.of() : List.copyOf(crashTimestamps);
        if (crashTimestamps.size() > MAX_CRASH_TIMESTAMPS) {
            throw new IllegalArgumentException("too many crash timestamps");
        }
        long previous = Long.MIN_VALUE;
        for (Long timestamp : crashTimestamps) {
            if (timestamp == null || timestamp < 0 || timestamp < previous) {
                throw new IllegalArgumentException("crash timestamps are non-negative and ascending");
            }
            previous = timestamp;
        }
        if (lastError != null) {
            if (lastError.length() > MAX_LAST_ERROR_CHARS) {
                throw new IllegalArgumentException("lastError is too long");
            }
            WireText.requireNoControl(lastError, "lastError");
        }
        if (reportedAtEpochMillis < 1) {
            throw new IllegalArgumentException("reportedAtEpochMillis must be positive");
        }
        if (version < 1) {
            throw new IllegalArgumentException("version must be positive");
        }
        health = health == null ? ServiceHealth.UNKNOWN : health;
        if (probeError != null) {
            if (probeError.length() > MAX_LAST_ERROR_CHARS) {
                throw new IllegalArgumentException("probeError is too long");
            }
            WireText.requireNoControl(probeError, "probeError");
        }
    }

    /** A report from an agent that knows no probe, so the health is not known. */
    public ServiceRuntimeReport(
            String serviceId,
            String agentId,
            ServiceDesiredState desiredState,
            ServiceActualState actualState,
            Long pid,
            Integer exitCode,
            int restartCount,
            List<Long> crashTimestamps,
            String lastError,
            long reportedAtEpochMillis,
            long version) {
        this(
                serviceId,
                agentId,
                desiredState,
                actualState,
                pid,
                exitCode,
                restartCount,
                crashTimestamps,
                lastError,
                reportedAtEpochMillis,
                version,
                ServiceHealth.UNKNOWN,
                null);
    }

    private static void requireUuid(String value, String field) {
        Objects.requireNonNull(value, field);
        if (!value.matches(UUID_SHAPE)) {
            throw new IllegalArgumentException(field + " must be a UUID");
        }
    }
}
