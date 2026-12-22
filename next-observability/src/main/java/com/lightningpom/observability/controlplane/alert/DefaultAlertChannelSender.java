package com.lightningpom.observability.controlplane.alert;

import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelSender;
import java.time.Instant;

/** Sends one channel by its config type; a failure in one transport never becomes another transport's send. */
public final class DefaultAlertChannelSender implements AlertChannelSender {

    private final WebhookAlertSender webhooks;
    private final EmailAlertSender emails;

    public DefaultAlertChannelSender(WebhookAlertSender webhooks, EmailAlertSender emails) {
        this.webhooks = webhooks;
        this.emails = emails;
    }

    @Override
    public Delivery send(AlertChannel channel, AlertChannelConfig config, String subject, String body, Instant now) {
        return switch (config) {
            case AlertChannelConfig.Webhook webhook -> webhooks.send(channel, webhook, subject, body, now);
            case AlertChannelConfig.Email email -> emails.send(channel, email, subject, body, now);
        };
    }
}
