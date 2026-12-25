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
package com.lightningpom.observability.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.observability.core.alert.AlertDelivery;
import com.lightningpom.observability.core.alert.AlertDeliveryKind;
import com.lightningpom.observability.core.alert.AlertDeliveryPolicy;
import com.lightningpom.observability.core.alert.AlertDeliveryStatus;
import com.lightningpom.observability.core.alert.AlertDeliveryStore;
import com.lightningpom.observability.core.alert.AlertEvent;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import com.lightningpom.observability.core.alert.AlertStateStore;
import java.time.Instant;
import java.util.Optional;

/**
 * Sends the deliveries that are due for one tenant. It runs under the evaluator's lease, so only one instance
 * touches a tenant at a time; a send that takes long enough to outlive the lease is retried from the row, not
 * from a second in-memory attempt.
 */
public final class DeliverAlertsUseCase {

    static final int DUE_LIMIT = 20;

    private final AlertDeliveryStore deliveries;
    private final AlertChannelStore channels;
    private final AlertChannelCipher cipher;
    private final AlertChannelSender sender;
    private final AlertStateStore states;
    private final AlertRuleStore rules;

    public DeliverAlertsUseCase(
            AlertDeliveryStore deliveries,
            AlertChannelStore channels,
            AlertChannelCipher cipher,
            AlertChannelSender sender,
            AlertStateStore states,
            AlertRuleStore rules) {
        this.deliveries = deliveries;
        this.channels = channels;
        this.cipher = cipher;
        this.sender = sender;
        this.states = states;
        this.rules = rules;
    }

    public int deliverDue(TenantId tenant, Instant now, int limit) {
        int attempted = 0;
        for (AlertDelivery delivery : deliveries.due(tenant, now, Math.min(limit, DUE_LIMIT))) {
            if (delivery.status() != AlertDeliveryStatus.PENDING) {
                continue;
            }
            Optional<AlertChannel> found = channels.find(tenant, delivery.channelId());
            if (found.isEmpty() || !found.get().enabled()) {
                dead(delivery, "channel unavailable", now);
                attempted++;
                continue;
            }
            AlertChannel channel = found.get();
            AlertMessage message = composeMessage(tenant, delivery, now);
            if (message == null) {
                attempted++;
                continue;
            }
            AlertChannelConfig config;
            try {
                config = cipher.open(channel.config());
            } catch (RuntimeException _) {
                dead(delivery, "the stored config cannot be opened", now);
                attempted++;
                continue;
            }
            AlertChannelSender.Delivery result = sender.send(channel, config, message.subject(), message.body(), now);
            attempted++;
            recordDeliveryResult(delivery, result, delivery.attempts() + 1, now);
        }
        return attempted;
    }

    /** Subject and body for one delivery, or null after marking it dead when its event or rule vanished. */
    private AlertMessage composeMessage(TenantId tenant, AlertDelivery delivery, Instant now) {
        if (delivery.kind() == AlertDeliveryKind.TEST) {
            return new AlertMessage(TestAlertChannelUseCase.SUBJECT, TestAlertChannelUseCase.BODY);
        }
        Optional<AlertEvent> event = states.findEvent(tenant, delivery.eventId());
        Optional<AlertRule> rule = event.flatMap(e -> rules.find(tenant, e.ruleId()));
        if (event.isEmpty() || rule.isEmpty()) {
            dead(delivery, "event or rule no longer exists", now);
            return null;
        }
        String subject =
                "[LightningPom] " + rule.get().name() + " " + event.get().state();
        String body = """
                规则：%s
                对象：%s
                当前值：%s
                阈值：%s
                时间：%s""".formatted(
                        rule.get().name(),
                        event.get().targetKey(),
                        event.get().value(),
                        event.get().threshold(),
                        event.get().evaluatedAt());
        return new AlertMessage(subject, body);
    }

    private record AlertMessage(String subject, String body) {}

    /** Persists the send outcome as sent, dead (final attempt/non-retryable) or pending with the next backoff. */
    private void recordDeliveryResult(
            AlertDelivery delivery, AlertChannelSender.Delivery result, int attempts, Instant now) {
        if (result.sent()) {
            deliveries.update(new AlertDelivery(
                    delivery.id(),
                    delivery.tenant(),
                    delivery.eventId(),
                    delivery.channelId(),
                    delivery.kind(),
                    AlertDeliveryStatus.SENT,
                    attempts,
                    delivery.resendCount(),
                    now,
                    now,
                    null,
                    delivery.createdAt()));
        } else if (attempts >= AlertDeliveryPolicy.MAX_ATTEMPTS || !result.retryable()) {
            deliveries.update(new AlertDelivery(
                    delivery.id(),
                    delivery.tenant(),
                    delivery.eventId(),
                    delivery.channelId(),
                    delivery.kind(),
                    AlertDeliveryStatus.DEAD,
                    attempts,
                    delivery.resendCount(),
                    now,
                    now,
                    result.detail(),
                    delivery.createdAt()));
        } else {
            deliveries.update(new AlertDelivery(
                    delivery.id(),
                    delivery.tenant(),
                    delivery.eventId(),
                    delivery.channelId(),
                    delivery.kind(),
                    AlertDeliveryStatus.PENDING,
                    attempts,
                    delivery.resendCount(),
                    AlertDeliveryPolicy.nextAttempt(attempts, now),
                    now,
                    result.detail(),
                    delivery.createdAt()));
        }
    }

    private void dead(AlertDelivery delivery, String reason, Instant now) {
        deliveries.update(new AlertDelivery(
                delivery.id(),
                delivery.tenant(),
                delivery.eventId(),
                delivery.channelId(),
                delivery.kind(),
                AlertDeliveryStatus.DEAD,
                delivery.attempts() + 1,
                delivery.resendCount(),
                now,
                now,
                reason,
                delivery.createdAt()));
    }
}
