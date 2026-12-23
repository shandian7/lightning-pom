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
