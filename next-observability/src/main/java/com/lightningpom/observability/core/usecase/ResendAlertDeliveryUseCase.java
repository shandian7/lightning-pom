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
import com.lightningpom.core.alert.AlertDeliveryNotFoundException;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.observability.core.alert.AlertDelivery;
import com.lightningpom.observability.core.alert.AlertDeliveryStatus;
import com.lightningpom.observability.core.alert.AlertDeliveryStore;
import java.time.Instant;
import java.util.UUID;

/**
 * Puts one delivery back in the pending queue without creating a second row. Attempts start over, the resend
 * counter and the last error stay, so an operator can see both the repair and what it repaired.
 */
public final class ResendAlertDeliveryUseCase {

    public static final Action ACTION = Action.MANAGE_ALERTS;

    public static final String VERB = "alert.delivery.resend";

    private final AlertDeliveryStore deliveries;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ResendAlertDeliveryUseCase(AlertDeliveryStore deliveries, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.deliveries = deliveries;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public AlertDelivery resend(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        AlertDelivery existing =
                deliveries.find(tenant, id).orElseThrow(() -> new AlertDeliveryNotFoundException("no such delivery"));
        if (existing.status() != AlertDeliveryStatus.DEAD) {
            throw new IllegalArgumentException("only a dead delivery can be resent; it is " + existing.status());
        }
        AlertDelivery reset = new AlertDelivery(
                existing.id(),
                existing.tenant(),
                existing.eventId(),
                existing.channelId(),
                existing.kind(),
                AlertDeliveryStatus.PENDING,
                0,
                existing.resendCount() + 1,
                now,
                existing.lastAttemptAt(),
                existing.lastError(),
                existing.createdAt());
        boolean requeued = unitOfWork.run(() -> {
            if (!deliveries.resend(reset)) {
                return false;
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    VERB,
                    AuditTargets.ALERT_DELIVERY + id,
                    AuditDetails.of("result", "requeued"),
                    now));
            return true;
        });
        if (!requeued) {
            throw new IllegalStateException("this delivery stopped being dead while the resend was being recorded");
        }
        return reset;
    }
}
