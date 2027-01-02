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
 * One executed check of one item. {@code value} is the kind's numeric reading (response time, days left,
 * percentage) and null when the probe produced no number; {@code message} is the human sentence shown beside
 * it. A reading is a point on the trend curve, so a failed probe still records a row.
 */
public record MonitorCheck(
        UUID id,
        TenantId tenant,
        UUID itemId,
        Instant checkedAt,
        MonitorStatus status,
        Double value,
        String message,
        int durationMillis) {

    public static final int MAX_MESSAGE_CHARS = 300;

    public MonitorCheck {
        if (message != null && message.length() > MAX_MESSAGE_CHARS) {
            message = message.substring(0, MAX_MESSAGE_CHARS);
        }
        if (durationMillis < 0) {
            durationMillis = 0;
        }
    }
}
