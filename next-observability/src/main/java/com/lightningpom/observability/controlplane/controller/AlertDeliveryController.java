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
package com.lightningpom.observability.controlplane.controller;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.observability.core.alert.AlertDelivery;
import com.lightningpom.observability.core.alert.AlertDeliveryKind;
import com.lightningpom.observability.core.alert.AlertDeliveryStatus;
import com.lightningpom.observability.core.usecase.ListAlertDeliveriesUseCase;
import com.lightningpom.observability.core.usecase.ResendAlertDeliveryUseCase;
import com.lightningpom.platform.controlplane.controller.ViewTimes;
import java.time.Clock;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The delivery queue: what was sent, what is dead, and the one manual repair. */
@RestController
@RequestMapping("/api/v1/alert-deliveries")
public class AlertDeliveryController {

    private final ListAlertDeliveriesUseCase list;
    private final ResendAlertDeliveryUseCase resend;
    private final Clock clock;

    public AlertDeliveryController(ListAlertDeliveriesUseCase list, ResendAlertDeliveryUseCase resend, Clock clock) {
        this.list = list;
        this.resend = resend;
        this.clock = clock;
    }

    @GetMapping
    public PageResult<AlertDeliveryView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return list.page(caller, caller.tenant(), PageRequest.of(current, size)).map(AlertDeliveryView::of);
    }

    @PostMapping("/{deliveryId}/resend")
    public AlertDeliveryView resend(@AuthenticationPrincipal Principal caller, @PathVariable String deliveryId) {
        return AlertDeliveryView.of(
                resend.resend(caller, caller.tenant(), Uuids.alertDelivery(deliveryId), clock.instant()));
    }

    /** The wire shape of a delivery: the domain row with its instants as epoch millis. */
    public record AlertDeliveryView(
            UUID id,
            TenantId tenant,
            UUID eventId,
            UUID channelId,
            AlertDeliveryKind kind,
            AlertDeliveryStatus status,
            int attempts,
            int resendCount,
            long nextAttemptAtEpochMillis,
            Long lastAttemptAtEpochMillis,
            String lastError,
            long createdAtEpochMillis) {

        static AlertDeliveryView of(AlertDelivery delivery) {
            return new AlertDeliveryView(
                    delivery.id(),
                    delivery.tenant(),
                    delivery.eventId(),
                    delivery.channelId(),
                    delivery.kind(),
                    delivery.status(),
                    delivery.attempts(),
                    delivery.resendCount(),
                    delivery.nextAttemptAt().toEpochMilli(),
                    ViewTimes.epochMilli(delivery.lastAttemptAt()),
                    delivery.lastError(),
                    delivery.createdAt().toEpochMilli());
        }
    }
}
