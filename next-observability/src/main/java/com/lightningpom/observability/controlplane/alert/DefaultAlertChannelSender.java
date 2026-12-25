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
