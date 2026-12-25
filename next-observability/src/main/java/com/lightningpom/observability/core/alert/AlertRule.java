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
package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One tenant's rule: what to watch, how loudly, who is responsible and which channels carry it. The owners and
 * channels are part of the row's value because both are written in the same transaction as the rule.
 *
 * <p>The 17 flat components are grouped into identity, trigger, audience and audit; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record AlertRule(
        AlertRuleIdentity identity, AlertRuleTrigger trigger, AlertRuleAudience audience, AlertRuleAudit audit) {

    public static final int MIN_REPEAT_MINUTES = 5;
    public static final int MAX_REPEAT_MINUTES = 1_440;
    public static final int MAX_RESOLVE_AFTER_CLEAN = 10;
    public static final int MAX_OWNERS = 20;
    public static final int MAX_CHANNELS = 10;

    public AlertRule {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(trigger, "trigger");
        Objects.requireNonNull(audience, "audience");
        Objects.requireNonNull(audit, "audit");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.tenant(), "tenant");
        Objects.requireNonNull(identity.name(), "name");
        Objects.requireNonNull(identity.type(), "type");
        Objects.requireNonNull(identity.severity(), "severity");
        Objects.requireNonNull(trigger.params(), "params");
        Objects.requireNonNull(audit.createdBy(), "createdBy");
        Objects.requireNonNull(audit.createdAt(), "createdAt");
        Objects.requireNonNull(audit.updatedBy(), "updatedBy");
        Objects.requireNonNull(audit.updatedAt(), "updatedAt");
        if (trigger.params().type() != identity.type()) {
            throw new IllegalArgumentException(
                    "the parameters describe " + trigger.params().type() + " but the rule is " + identity.type());
        }
        if (trigger.repeatMinutes() < MIN_REPEAT_MINUTES || trigger.repeatMinutes() > MAX_REPEAT_MINUTES) {
            throw new IllegalArgumentException(
                    "repeatMinutes must be " + MIN_REPEAT_MINUTES + " to " + MAX_REPEAT_MINUTES);
        }
        if (trigger.resolveAfterClean() < 1 || trigger.resolveAfterClean() > MAX_RESOLVE_AFTER_CLEAN) {
            throw new IllegalArgumentException("resolveAfterClean must be 1 to " + MAX_RESOLVE_AFTER_CLEAN);
        }
        audience = new AlertRuleAudience(List.copyOf(audience.ownerIds()), List.copyOf(audience.channelIds()));
        if (audience.ownerIds().size() > MAX_OWNERS) {
            throw new IllegalArgumentException("a rule has at most " + MAX_OWNERS + " owners");
        }
        if (audience.channelIds().size() > MAX_CHANNELS) {
            throw new IllegalArgumentException("a rule has at most " + MAX_CHANNELS + " channels");
        }
    }

    public AlertRule(
            UUID id,
            TenantId tenant,
            String name,
            AlertRuleType type,
            AlertSeverity severity,
            boolean enabled,
            AlertRuleParams params,
            int repeatMinutes,
            int resolveAfterClean,
            boolean notifyOnResolve,
            Instant silentUntil,
            List<UUID> ownerIds,
            List<UUID> channelIds,
            String createdBy,
            Instant createdAt,
            String updatedBy,
            Instant updatedAt) {
        this(
                new AlertRuleIdentity(id, tenant, name, type, severity),
                new AlertRuleTrigger(enabled, params, repeatMinutes, resolveAfterClean, notifyOnResolve, silentUntil),
                new AlertRuleAudience(ownerIds, channelIds),
                new AlertRuleAudit(createdBy, createdAt, updatedBy, updatedAt));
    }

    public UUID id() {
        return identity.id();
    }

    public TenantId tenant() {
        return identity.tenant();
    }

    public String name() {
        return identity.name();
    }

    public AlertRuleType type() {
        return identity.type();
    }

    public AlertSeverity severity() {
        return identity.severity();
    }

    public boolean enabled() {
        return trigger.enabled();
    }

    public AlertRuleParams params() {
        return trigger.params();
    }

    public int repeatMinutes() {
        return trigger.repeatMinutes();
    }

    public int resolveAfterClean() {
        return trigger.resolveAfterClean();
    }

    public boolean notifyOnResolve() {
        return trigger.notifyOnResolve();
    }

    public Instant silentUntil() {
        return trigger.silentUntil();
    }

    public List<UUID> ownerIds() {
        return audience.ownerIds();
    }

    public List<UUID> channelIds() {
        return audience.channelIds();
    }

    public String createdBy() {
        return audit.createdBy();
    }

    public Instant createdAt() {
        return audit.createdAt();
    }

    public String updatedBy() {
        return audit.updatedBy();
    }

    public Instant updatedAt() {
        return audit.updatedAt();
    }
}
