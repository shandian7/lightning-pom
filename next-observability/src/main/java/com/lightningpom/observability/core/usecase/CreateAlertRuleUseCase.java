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
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleOwners;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import com.lightningpom.observability.core.alert.AlertSeverity;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Records one rule together with its owners and channels. The caller's tenant is checked against every owner
 * and channel before anything is written; a rule that points at somebody else's channel is a refused request,
 * not a row to be cleaned up later.
 */
public final class CreateAlertRuleUseCase {

    public static final Action ACTION = Action.MANAGE_ALERTS;

    public static final String VERB = "alert.rule.create";

    private final AlertRuleStore rules;
    private final AlertRuleOwners owners;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public CreateAlertRuleUseCase(
            AlertRuleStore rules, AlertRuleOwners owners, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.rules = rules;
        this.owners = owners;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public AlertRule create(
            Principal caller,
            TenantId tenant,
            String name,
            AlertSeverity severity,
            boolean enabled,
            boolean notifyOnResolve,
            AlertRuleOwners.Values input,
            Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        String normalized = AlertRuleNames.require(name);
        owners.require(tenant, input.ownerIds(), input.channelIds());
        AlertRule rule = new AlertRule(
                UUID.randomUUID(),
                tenant,
                normalized,
                input.params().type(),
                severity,
                enabled,
                input.params(),
                input.repeatMinutes(),
                input.resolveAfterClean(),
                notifyOnResolve,
                null,
                List.copyOf(input.ownerIds()),
                List.copyOf(input.channelIds()),
                caller.id(),
                now,
                caller.id(),
                now);
        String detail = AuditDetails.of("name", normalized, "kind", rule.type().name(), "result", "created");
        unitOfWork.run(() -> {
            rules.create(rule);
            audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.ALERT_RULE + rule.id(), detail, now));
            return null;
        });
        return rule;
    }
}
