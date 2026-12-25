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
package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One logical delivery: one event to one channel. Retries move this row's attempt counter and next attempt;
 * they do not create new rows, so the history stays one row per (event, channel).
 */
public record AlertDelivery(
        UUID id,
        TenantId tenant,
        UUID eventId,
        UUID channelId,
        AlertDeliveryKind kind,
        AlertDeliveryStatus status,
        int attempts,
        int resendCount,
        Instant nextAttemptAt,
        Instant lastAttemptAt,
        String lastError,
        Instant createdAt) {

    public AlertDelivery {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(channelId, "channelId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(nextAttemptAt, "nextAttemptAt");
        Objects.requireNonNull(createdAt, "createdAt");
        if (kind == AlertDeliveryKind.ALERT && eventId == null) {
            throw new IllegalArgumentException("an alert delivery needs its event");
        }
        if (attempts < 0 || resendCount < 0) {
            throw new IllegalArgumentException("delivery counters must not be negative");
        }
    }
}
