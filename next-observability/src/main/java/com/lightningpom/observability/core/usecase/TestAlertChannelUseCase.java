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
import com.lightningpom.core.alert.AlertChannelNotFoundException;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.observability.core.alert.AlertDelivery;
import com.lightningpom.observability.core.alert.AlertDeliveryKind;
import com.lightningpom.observability.core.alert.AlertDeliveryStatus;
import com.lightningpom.observability.core.alert.AlertDeliveryStore;
import java.time.Instant;
import java.util.UUID;

/**
 * Sends one fixed test message through the stored channel. The message carries no rule or event data, so a
 * test can never be mistaken for a real alert; the audit row names the channel and whether it was accepted.
 */
public final class TestAlertChannelUseCase {

    public static final Action ACTION = Action.MANAGE_ALERT_CHANNELS;

    public static final String VERB = "alert.channel.test";

    static final String SUBJECT = "LightningPom 测试通知";

    static final String BODY = "这是一条测试通知。收到它说明通道配置可以被打开并发送。";

    private final AlertChannelStore channels;
    private final AlertChannelCipher cipher;
    private final AlertChannelSender sender;
    private final AlertDeliveryStore deliveries;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public TestAlertChannelUseCase(
            AlertChannelStore channels,
            AlertChannelCipher cipher,
            AlertChannelSender sender,
            AlertDeliveryStore deliveries,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.channels = channels;
        this.cipher = cipher;
        this.sender = sender;
        this.deliveries = deliveries;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public AlertChannelSender.Delivery test(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        AlertChannel channel =
                channels.find(tenant, id).orElseThrow(() -> new AlertChannelNotFoundException("no such channel"));
        AlertChannelConfig config;
        try {
            config = cipher.open(channel.config());
        } catch (RuntimeException cannotOpen) {
            throw new IllegalStateException(
                    "the stored channel config cannot be opened by this deployment", cannotOpen);
        }
        AlertChannelSender.Delivery delivery = sender.send(channel, config, SUBJECT, BODY, now);
        AlertDelivery row = new AlertDelivery(
                UUID.randomUUID(),
                tenant,
                null,
                channel.id(),
                AlertDeliveryKind.TEST,
                delivery.sent() ? AlertDeliveryStatus.SENT : AlertDeliveryStatus.DEAD,
                1,
                0,
                now,
                now,
                delivery.sent() ? null : delivery.detail(),
                now);
        String detail = AuditDetails.of(
                "name", channel.name(), "kind", channel.kind().name(), "result", delivery.sent() ? "sent" : "failed");
        unitOfWork.run(() -> {
            deliveries.create(row);
            audit.append(
                    AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.ALERT_CHANNEL + channel.id(), detail, now));
            return null;
        });
        return delivery;
    }
}
