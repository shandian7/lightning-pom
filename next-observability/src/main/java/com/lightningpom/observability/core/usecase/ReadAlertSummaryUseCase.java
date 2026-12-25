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
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.observability.core.alert.AlertDeliveryStore;
import com.lightningpom.observability.core.alert.AlertRuleStore;

/**
 * The alert page's counts, without the rows behind them.
 *
 * <p>The front page used to read two hundred rules and two hundred deliveries to draw two charts and a KPI.
 * That made the landing screen's cost proportional to how much alert history a tenant had accumulated, which
 * is the opposite of what a summary should do: an operator with ten thousand dead deliveries paid more to see
 * "many" than an operator with ten. One aggregate row per store replaces both list reads and, because the
 * database does the counting inside the tenant filter, an empty tenant still gets every bucket named as zero.
 *
 * <p>One permission, {@code READ_ALERTS}, covers both halves: the counts are a projection of the rule and
 * delivery pages, so calling this must not be easier than reading either. The tenant is the caller's own,
 * checked by the authorizer as well as baked into both statements, so a caller cannot aggregate somebody
 * else's queue by naming it.
 *
 * <p>Nothing here writes an audit row: it is a read, and a chart that polls must not grow the chain.
 */
public final class ReadAlertSummaryUseCase {

    public static final Action ACTION = Action.READ_ALERTS;

    private final AlertRuleStore rules;
    private final AlertDeliveryStore deliveries;

    public ReadAlertSummaryUseCase(AlertRuleStore rules, AlertDeliveryStore deliveries) {
        this.rules = rules;
        this.deliveries = deliveries;
    }

    public AlertSummary summary(Principal caller, TenantId tenant) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        AlertRuleStore.Summary ruleCounts = rules.summary(tenant);
        AlertDeliveryStore.Summary deliveryCounts = deliveries.summary(tenant);
        return new AlertSummary(
                new RuleSummary(
                        ruleCounts.total(),
                        ruleCounts.enabled(),
                        new SeverityCounts(ruleCounts.critical(), ruleCounts.warning(), ruleCounts.info())),
                new DeliverySummary(
                        deliveryCounts.total(),
                        new StatusCounts(deliveryCounts.pending(), deliveryCounts.sent(), deliveryCounts.dead())));
    }

    /** The three buckets a rule's severity can land in, fixed so a new enum value cannot silently vanish. */
    public record SeverityCounts(int critical, int warning, int info) {}

    public record RuleSummary(int total, int enabled, SeverityCounts bySeverity) {}

    /** The three delivery states, same reason as {@link SeverityCounts}: every state has a number. */
    public record StatusCounts(int pending, int sent, int dead) {}

    public record DeliverySummary(int total, StatusCounts byStatus) {}

    public record AlertSummary(RuleSummary rules, DeliverySummary deliveries) {}
}
