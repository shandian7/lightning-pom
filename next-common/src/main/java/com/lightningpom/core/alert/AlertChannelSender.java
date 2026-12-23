package com.lightningpom.core.alert;

import java.time.Instant;

/** One outbound attempt. The transport decides its own timeouts; the caller only sees the verdict. */
public interface AlertChannelSender {

    /**
     * @param subject short line for the transport's own subject field (email) or event name (webhook)
     * @param body the fixed notification body, never user free text
     */
    Delivery send(AlertChannel channel, AlertChannelConfig config, String subject, String body, Instant now);

    record Delivery(boolean sent, String detail, boolean retryable) {
        public Delivery {
            if (detail != null && detail.length() > 400) {
                detail = detail.substring(0, 400);
            }
        }

        /** The old two-field shape: an unsuccessful send with no status is treated as transient. */
        public Delivery(boolean sent, String detail) {
            this(sent, detail, !sent);
        }
    }

    /**
     * A short, single-line cause text for a delivery detail: the operator reading the channel's last
     * failure should see why it failed, not just that it failed. Newlines flatten so one delivery row
     * stays one row, and the cap keeps the fixed prefix in view.
     */
    static String boundedCause(Throwable cause) {
        String text = String.valueOf(cause.getMessage())
                .replace("\r", " ")
                .replace("\n", " ")
                .strip();
        return text.length() > 160 ? text.substring(0, 160) : text;
    }
}
