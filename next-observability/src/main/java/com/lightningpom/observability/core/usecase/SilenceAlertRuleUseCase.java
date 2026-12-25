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

/**
 * Sets or clears one rule's silence stamp. Events and state still move while a rule is silent; only the
 * notification is suppressed, which is why this is not the same operation as disabling the rule.
 */
public final class SilenceAlertRuleUseCase {

    public static final Action ACTION = Action.MANAGE_ALERTS;

    public static final String VERB = "alert.rule.silence";

    private final AlertRuleStore rules;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public SilenceAlertRuleUseCase(AlertRuleStore rules, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.rules = rules;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public AlertRule silence(Principal caller, TenantId tenant, UUID id, Instant until, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        AlertRule existing = rules.find(tenant, id).orElseThrow(() -> new AlertRuleNotFoundException("no such rule"));
        if (until != null && !existing.enabled()) {
            throw new IllegalArgumentException("a disabled rule has nothing to silence; clear the old stamp instead");
        }
        if (until != null && !until.isAfter(now)) {
            throw new IllegalArgumentException("silentUntil must be in the future; send null to clear it");
        }
        String detail = AuditDetails.of("name", existing.name(), "result", until == null ? "cleared" : "silenced");
        boolean moved = unitOfWork.run(() -> {
            if (!rules.silenceIfUnchanged(tenant, id, until, caller.id(), now, existing.updatedAt())) {
                return false;
            }
            audit.append(AuditEvent.of(tenant, caller.id(), VERB, AuditTargets.ALERT_RULE + id, detail, now));
            return true;
        });
        if (!moved) {
            throw new IllegalStateException("this alert rule changed while the silence was being saved");
        }
        return rules.find(tenant, id).orElseThrow(() -> new AlertRuleNotFoundException("no such rule"));
    }
}
