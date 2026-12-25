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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.observability.core.alert.AlertDelivery;
import com.lightningpom.observability.core.alert.AlertDeliveryStore;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * One aggregate row per store, shaped into the four objects the console consumes.
 *
 * <p>The counting itself is held by the JDBC store tests, where the tenant predicate and the CASE buckets live.
 * This suite holds the wiring above it: every bucket arrives even when the store has no rows, both stores are
 * asked for the caller's tenant, an observer (who may already read both alert pages) is not made less able to
 * read their summary, and a caller naming another tenant never reaches an aggregate at all.
 */
class ReadAlertSummaryUseCaseTest {

    private static final TenantId HOME = TenantId.STANDALONE;
    private static final TenantId ELSEWHERE = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000ee"));
    private static final Principal OWNER = new Principal("operator", HOME, Set.of(Role.OWNER));

    @Test
    void everyBucketArrivesInTheShapeTheConsoleReads() {
        Rules rules = new Rules(Map.of(HOME, new AlertRuleStore.Summary(4, 3, 1, 2, 1)));
        Deliveries deliveries = new Deliveries(Map.of(HOME, new AlertDeliveryStore.Summary(5, 2, 2, 1)));

        ReadAlertSummaryUseCase.AlertSummary summary =
                new ReadAlertSummaryUseCase(rules, deliveries).summary(OWNER, HOME);

        assertEquals(
                new ReadAlertSummaryUseCase.AlertSummary(
                        new ReadAlertSummaryUseCase.RuleSummary(
                                4, 3, new ReadAlertSummaryUseCase.SeverityCounts(1, 2, 1)),
                        new ReadAlertSummaryUseCase.DeliverySummary(
                                5, new ReadAlertSummaryUseCase.StatusCounts(2, 2, 1))),
                summary);
        assertEquals(HOME, rules.asked, "the rule aggregate is the caller's tenant, not the store's first row");
        assertEquals(HOME, deliveries.asked);
    }

    /** An empty tenant and an unread tenant must not look alike: the zero buckets are a real answer. */
    @Test
    void anEmptyTenantStillGetsEveryBucketAsZero() {
        ReadAlertSummaryUseCase.AlertSummary summary =
                new ReadAlertSummaryUseCase(new Rules(Map.of()), new Deliveries(Map.of())).summary(OWNER, HOME);

        assertEquals(0, summary.rules().total());
        assertEquals(0, summary.rules().enabled());
        assertEquals(0, summary.rules().bySeverity().critical());
        assertEquals(0, summary.rules().bySeverity().warning());
        assertEquals(0, summary.rules().bySeverity().info());
        assertEquals(0, summary.deliveries().total());
        assertEquals(0, summary.deliveries().byStatus().pending());
        assertEquals(0, summary.deliveries().byStatus().sent());
        assertEquals(0, summary.deliveries().byStatus().dead());
    }

    /** The same grant the rule and delivery pages already use, so a summary is not a second, easier door. */
    @Test
    void theObserverWhoMayReadBothPagesMayReadTheirSummary() {
        Principal observer = new Principal("watcher", HOME, Set.of(Role.OBSERVER));

        new ReadAlertSummaryUseCase(new Rules(Map.of()), new Deliveries(Map.of())).summary(observer, HOME);
    }

    @Test
    void aCallerWithNoAlertGrantIsRefusedBeforeEitherStoreIsAsked() {
        Rules rules = new Rules(Map.of(HOME, new AlertRuleStore.Summary(1, 1, 1, 0, 0)));
        Deliveries deliveries = new Deliveries(Map.of(HOME, new AlertDeliveryStore.Summary(1, 1, 0, 0)));
        Principal nobody = new Principal("nobody", HOME, Set.of());

        assertThrows(
                AuthorizationException.class,
                () -> new ReadAlertSummaryUseCase(rules, deliveries).summary(nobody, HOME));
        assertNull(rules.asked);
        assertNull(deliveries.asked);
    }

    @Test
    void namingAnotherTenantIsRefusedRatherThanAggregated() {
        Rules rules = new Rules(Map.of(ELSEWHERE, new AlertRuleStore.Summary(9, 9, 9, 0, 0)));
        Deliveries deliveries = new Deliveries(Map.of(ELSEWHERE, new AlertDeliveryStore.Summary(9, 9, 0, 0)));

        assertThrows(
                AuthorizationException.class,
                () -> new ReadAlertSummaryUseCase(rules, deliveries).summary(OWNER, ELSEWHERE));
        assertNull(rules.asked, "a refused tenant must not reach the aggregate, even to count it");
        assertNull(deliveries.asked);
    }

    /** A rule store that answers the summary row and refuses every row-shaped read: this use case needs one. */
    private static final class Rules implements AlertRuleStore {

        private final Map<TenantId, Summary> summaries;
        private TenantId asked;

        private Rules(Map<TenantId, Summary> summaries) {
            this.summaries = summaries;
        }

        @Override
        public Summary summary(TenantId tenant) {
            asked = tenant;
            return summaries.getOrDefault(tenant, new Summary(0, 0, 0, 0, 0));
        }

        @Override
        public PageResult<AlertRule> page(TenantId tenant, PageRequest request) {
            throw new UnsupportedOperationException("the summary needs no rows");
        }

        @Override
        public Optional<AlertRule> find(TenantId tenant, UUID id) {
            throw new UnsupportedOperationException("the summary needs no rows");
        }

        @Override
        public List<AlertRule> listEnabled(TenantId tenant) {
            throw new UnsupportedOperationException("the summary needs no rows");
        }

        @Override
        public void create(AlertRule rule) {
            throw new UnsupportedOperationException("the summary reads");
        }

        @Override
        public void update(AlertRule rule) {
            throw new UnsupportedOperationException("the summary reads");
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            throw new UnsupportedOperationException("the summary reads");
        }

        @Override
        public boolean referencedByRules(TenantId tenant, UUID channelId) {
            throw new UnsupportedOperationException("the summary needs no rows");
        }

        @Override
        public void silence(TenantId tenant, UUID id, Instant silentUntil, String updatedBy, Instant now) {
            throw new UnsupportedOperationException("the summary reads");
        }
    }

    private static final class Deliveries implements AlertDeliveryStore {

        private final Map<TenantId, Summary> summaries;
        private TenantId asked;

        private Deliveries(Map<TenantId, Summary> summaries) {
            this.summaries = summaries;
        }

        @Override
        public Summary summary(TenantId tenant) {
            asked = tenant;
            return summaries.getOrDefault(tenant, new Summary(0, 0, 0, 0));
        }

        @Override
        public void create(AlertDelivery delivery) {
            throw new UnsupportedOperationException("the summary reads");
        }

        @Override
        public List<AlertDelivery> due(TenantId tenant, Instant now, int limit) {
            throw new UnsupportedOperationException("the summary needs no rows");
        }

        @Override
        public Optional<AlertDelivery> find(TenantId tenant, UUID id) {
            throw new UnsupportedOperationException("the summary needs no rows");
        }

        @Override
        public void update(AlertDelivery delivery) {
            throw new UnsupportedOperationException("the summary reads");
        }

        @Override
        public PageResult<AlertDelivery> page(TenantId tenant, PageRequest request) {
            throw new UnsupportedOperationException("the summary needs no rows");
        }
    }
}
