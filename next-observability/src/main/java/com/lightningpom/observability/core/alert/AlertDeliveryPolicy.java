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

import com.lightningpom.core.alert.AlertChannelSender.Delivery;
import java.time.Duration;
import java.time.Instant;

/**
 * The bounded retry ladder and the one classification that matters: a 429 or a 5xx is worth retrying, any other
 * 4xx is a configuration mistake and should dead-letter immediately.
 */
public final class AlertDeliveryPolicy {

    public static final int MAX_ATTEMPTS = 5;

    private static final Duration[] BACKOFF = {
        Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(30), Duration.ofHours(2), Duration.ofHours(6)
    };

    private AlertDeliveryPolicy() {}

    public static Instant nextAttempt(int attempts, Instant now) {
        int index = Math.min(Math.max(attempts - 1, 0), BACKOFF.length - 1);
        return now.plus(BACKOFF[index]);
    }

    public static boolean retryable(Delivery delivery) {
        return !delivery.sent() && delivery.retryable();
    }
}
