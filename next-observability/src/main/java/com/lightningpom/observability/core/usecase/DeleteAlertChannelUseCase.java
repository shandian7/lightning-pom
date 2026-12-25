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
import com.lightningpom.core.alert.AlertChannelNotFoundException;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import java.time.Instant;
import java.util.UUID;

/** Forgets one channel. Deleting a row is what makes its credential unreachable. */
public final class DeleteAlertChannelUseCase {

    public static final Action ACTION = Action.MANAGE_ALERT_CHANNELS;

    public static final String VERB = "alert.channel.delete";

    private final AlertChannelStore channels;
    private final AlertRuleStore rules;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public DeleteAlertChannelUseCase(
            AlertChannelStore channels, AlertRuleStore rules, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.channels = channels;
        this.rules = rules;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public void delete(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        AlertChannel existing =
                channels.find(tenant, id).orElseThrow(() -> new AlertChannelNotFoundException("no such channel"));
        if (rules.referencedByRules(tenant, id)) {
            throw new IllegalArgumentException("a rule still names this channel; change the rule first");
        }
        String detail =
                AuditDetails.of("name", existing.name(), "kind", existing.kind().name());
        unitOfWork.run(() -> {
            if (!channels.delete(tenant, id)) {
                throw new AlertChannelNotFoundException("no such channel");
            }
            audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.ALERT_CHANNEL + id, detail, now));
            return null;
        });
    }
}
