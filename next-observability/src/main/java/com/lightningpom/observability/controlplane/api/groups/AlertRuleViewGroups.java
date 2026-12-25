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
package com.lightningpom.observability.controlplane.api.groups;

import com.lightningpom.observability.core.alert.AlertRuleParams;
import com.lightningpom.observability.core.alert.AlertRuleType;
import com.lightningpom.observability.core.alert.AlertSeverity;
import java.util.List;
import java.util.UUID;

/** Grouped fields for the alert rule view. */
public final class AlertRuleViewGroups {

    private AlertRuleViewGroups() {}

    public record RuleViewIdentity(UUID id, String name, AlertRuleType type, AlertSeverity severity, boolean enabled) {}

    public record RuleViewPolicy(
            AlertRuleParams params,
            int repeatMinutes,
            int resolveAfterClean,
            boolean notifyOnResolve,
            Long silentUntilEpochMillis) {}

    public record RuleViewAudience(List<UUID> ownerUserIds, List<UUID> channelIds) {}

    public record RuleViewAudit(
            String createdBy, long createdAtEpochMillis, String updatedBy, long updatedAtEpochMillis) {}
}
