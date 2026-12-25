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
import com.lightningpom.core.alert.AlertRuleNotFoundException;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import java.time.Instant;
import java.util.UUID;

/** Forgets one rule; its owners and channel links go with it. */
public final class DeleteAlertRuleUseCase {

    public static final Action ACTION = Action.MANAGE_ALERTS;

    public static final String VERB = "alert.rule.delete";

    private final AlertRuleStore rules;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public DeleteAlertRuleUseCase(AlertRuleStore rules, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.rules = rules;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public void delete(Principal caller, TenantId tenant, UUID id, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        AlertRule existing = rules.find(tenant, id).orElseThrow(() -> new AlertRuleNotFoundException("no such rule"));
        String detail =
                AuditDetails.of("name", existing.name(), "kind", existing.type().name());
        unitOfWork.run(() -> {
            if (!rules.delete(tenant, id)) {
                throw new AlertRuleNotFoundException("no such rule");
            }
            audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.ALERT_RULE + id, detail, now));
            return null;
        });
    }
}
