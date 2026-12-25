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

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.observability.controlplane.api.groups.AlertRuleViewGroups.RuleViewAudience;
import com.lightningpom.observability.controlplane.api.groups.AlertRuleViewGroups.RuleViewAudit;
import com.lightningpom.observability.controlplane.api.groups.AlertRuleViewGroups.RuleViewIdentity;
import com.lightningpom.observability.controlplane.api.groups.AlertRuleViewGroups.RuleViewPolicy;
import com.lightningpom.observability.core.alert.AlertRuleParams;
import com.lightningpom.observability.core.alert.AlertRuleType;
import com.lightningpom.observability.core.alert.AlertSeverity;
import java.util.List;
import java.util.UUID;

@SuppressWarnings("PMD.ExcessiveParameterList")
public record RuleView(
        @JsonUnwrapped RuleViewIdentity identity,
        @JsonUnwrapped RuleViewPolicy policy,
        @JsonUnwrapped RuleViewAudience audience,
        @JsonUnwrapped RuleViewAudit audit) {
    public RuleView(
            UUID id,
            String name,
            AlertRuleType type,
            AlertSeverity severity,
            boolean enabled,
            AlertRuleParams params,
            int repeatMinutes,
            int resolveAfterClean,
            boolean notifyOnResolve,
            Long silentUntilEpochMillis,
            List<UUID> ownerUserIds,
            List<UUID> channelIds,
            String createdBy,
            long createdAtEpochMillis,
            String updatedBy,
            long updatedAtEpochMillis) {
        this(
                new RuleViewIdentity(id, name, type, severity, enabled),
                new RuleViewPolicy(params, repeatMinutes, resolveAfterClean, notifyOnResolve, silentUntilEpochMillis),
                new RuleViewAudience(ownerUserIds, channelIds),
                new RuleViewAudit(createdBy, createdAtEpochMillis, updatedBy, updatedAtEpochMillis));
    }

    public UUID id() {
        return identity.id();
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
        return identity.enabled();
    }

    public AlertRuleParams params() {
        return policy.params();
    }

    public int repeatMinutes() {
        return policy.repeatMinutes();
    }

    public int resolveAfterClean() {
        return policy.resolveAfterClean();
    }

    public boolean notifyOnResolve() {
        return policy.notifyOnResolve();
    }

    public Long silentUntilEpochMillis() {
        return policy.silentUntilEpochMillis();
    }

    public List<UUID> ownerUserIds() {
        return audience.ownerUserIds();
    }

    public List<UUID> channelIds() {
        return audience.channelIds();
    }

    public String createdBy() {
        return audit.createdBy();
    }

    public long createdAtEpochMillis() {
        return audit.createdAtEpochMillis();
    }

    public String updatedBy() {
        return audit.updatedBy();
    }

    public long updatedAtEpochMillis() {
        return audit.updatedAtEpochMillis();
    }
}
