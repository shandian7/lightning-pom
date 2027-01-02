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
package com.lightningpom.observability.core.monitor;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One monitor item: what to check ({@link Config}), how often, the transition memory the notifier needs
 * ({@link RunState}) and who wired it.
 *
 * <p>The configuration and the state travel as two value objects rather than fifteen flat components so a
 * positional call cannot swap two adjacent strings; the state columns live on the item row because the
 * scheduler and notifier both already hold it, and the check history is a separate table.
 */
public record MonitorItem(
        UUID id,
        TenantId tenant,
        String name,
        Config config,
        int intervalMinutes,
        int repeatMinutes,
        boolean enabled,
        RunState state,
        List<UUID> channelIds,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt) {

    public static final int MIN_INTERVAL_MINUTES = 1;
    public static final int MAX_INTERVAL_MINUTES = 1440;
    public static final int MIN_REPEAT_MINUTES = 5;
    public static final int MAX_REPEAT_MINUTES = 1440;
    public static final int DEFAULT_REPEAT_MINUTES = 30;
    public static final int MAX_CHANNELS = 10;

    public MonitorItem {
        channelIds = channelIds == null ? List.of() : List.copyOf(channelIds);
        if (state == null) {
            state = new RunState(MonitorStatus.UNKNOWN, null, null, null, null);
        }
    }

    /** What the item checks: the kind and its normalized target parameters. */
    public record Config(MonitorKind kind, String target, String metric, Integer threshold) {}

    /** The transition memory of the item: last judged status, last check, last notice and next due time. */
    public record RunState(
            MonitorStatus status,
            Instant lastCheckedAt,
            String lastDetail,
            Instant lastNotifiedAt,
            Instant nextCheckAt) {
        public RunState {
            if (status == null) {
                status = MonitorStatus.UNKNOWN;
            }
        }
    }

    public static String requireName(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("监控项名称不能为空");
        }
        String trimmed = raw.trim();
        if (trimmed.length() > 128) {
            throw new IllegalArgumentException("监控项名称最多 128 个字符");
        }
        return trimmed;
    }

    public static int requireInterval(Integer value) {
        if (value == null) {
            throw new IllegalArgumentException("检查周期不能为空");
        }
        if (value < MIN_INTERVAL_MINUTES || value > MAX_INTERVAL_MINUTES) {
            throw new IllegalArgumentException("检查周期必须在 1 到 1440 分钟之间");
        }
        return value;
    }

    public static int optionalRepeat(Integer value) {
        if (value == null) {
            return DEFAULT_REPEAT_MINUTES;
        }
        if (value < MIN_REPEAT_MINUTES || value > MAX_REPEAT_MINUTES) {
            throw new IllegalArgumentException("重复通知间隔必须在 5 到 1440 分钟之间");
        }
        return value;
    }

    /** Same item with its state columns advanced after one check. */
    public MonitorItem afterCheck(
            MonitorStatus newStatus, Instant now, String detail, Instant notifiedAt, Instant newNextCheckAt) {
        return new MonitorItem(
                id,
                tenant,
                name,
                config,
                intervalMinutes,
                repeatMinutes,
                enabled,
                new RunState(newStatus, now, detail, notifiedAt, newNextCheckAt),
                channelIds,
                createdBy,
                createdAt,
                updatedBy,
                updatedAt);
    }
}
