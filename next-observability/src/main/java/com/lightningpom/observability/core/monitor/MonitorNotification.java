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
import java.util.UUID;

/**
 * One queued monitor notification for one channel: written when a monitor changes state (or repeats while
 * still unhealthy) and sent afterwards, so a slow or dead channel never blocks the check that produced it.
 */
public record MonitorNotification(
        UUID id,
        TenantId tenant,
        UUID itemId,
        UUID channelId,
        Kind kind,
        Status status,
        int attempts,
        String lastError,
        Instant createdAt,
        Instant sentAt) {

    public enum Kind {
        DOWN,
        RECOVERY
    }

    public enum Status {
        PENDING,
        SENT,
        DEAD
    }
}
