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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.observability.core.alert.AlertDelivery;
import com.lightningpom.observability.core.alert.AlertDeliveryKind;
import com.lightningpom.observability.core.alert.AlertDeliveryStatus;
import com.lightningpom.observability.core.alert.AlertDeliveryStore;
import com.lightningpom.observability.core.alert.AlertEvent;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import com.lightningpom.observability.core.alert.AlertState;
import com.lightningpom.observability.core.alert.AlertStateStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DeliverAlertsUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-16T20:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final UUID CHANNEL = UUID.randomUUID();

    private final Deliveries deliveries = new Deliveries();
    private final Channels channels = new Channels();

    @Test
    void aSuccessfulTestDeliveryIsSent() {
        deliveries.rows.add(testDelivery(0));
        DeliverAlertsUseCase worker = worker(new AlertChannelSender.Delivery(true, "HTTP 200", false));

        assertEquals(1, worker.deliverDue(TENANT, NOW, 10));
        assertEquals(AlertDeliveryStatus.SENT, deliveries.rows.getFirst().status());
        assertEquals(1, deliveries.rows.getFirst().attempts());
    }

    @Test
    void aRetryableFailureWalksTheLadderAndThenDies() {
        AlertDelivery row = testDelivery(0);
        deliveries.rows.add(row);
        DeliverAlertsUseCase worker = worker(new AlertChannelSender.Delivery(false, "HTTP 500", true));

        worker.deliverDue(TENANT, NOW, 10);
        assertEquals(AlertDeliveryStatus.PENDING, deliveries.rows.getFirst().status());
        assertEquals(1, deliveries.rows.getFirst().attempts());
        assertEquals(NOW.plusSeconds(60), deliveries.rows.getFirst().nextAttemptAt());

        deliveries.rows.set(0, withAttempts(deliveries.rows.getFirst(), 4));
        worker.deliverDue(TENANT, NOW, 10);
        assertEquals(AlertDeliveryStatus.DEAD, deliveries.rows.getFirst().status());
        assertEquals(5, deliveries.rows.getFirst().attempts());
    }

    @Test
    void aNonRetryableFailureDiesImmediatelyAndAMissingChannelDoesToo() {
        deliveries.rows.add(testDelivery(0));
        DeliverAlertsUseCase worker = worker(new AlertChannelSender.Delivery(false, "HTTP 404", false));
        worker.deliverDue(TENANT, NOW, 10);
        assertEquals(AlertDeliveryStatus.DEAD, deliveries.rows.getFirst().status());

        deliveries.rows.clear();
        deliveries.rows.add(testDelivery(0));
        channels.exists = false;
        worker.deliverDue(TENANT, NOW, 10);
        assertEquals(AlertDeliveryStatus.DEAD, deliveries.rows.getFirst().status());
        assertTrue(deliveries.rows.getFirst().lastError().contains("channel"));
    }

    private DeliverAlertsUseCase worker(AlertChannelSender.Delivery result) {
        AlertChannelSender sender = (channel, config, subject, body, now) -> result;
        return new DeliverAlertsUseCase(deliveries, channels, new Cipher(), sender, new NoStates(), new NoRules());
    }

    private static AlertDelivery testDelivery(int attempts) {
        return new AlertDelivery(
                UUID.randomUUID(),
                TENANT,
                null,
                CHANNEL,
                AlertDeliveryKind.TEST,
                AlertDeliveryStatus.PENDING,
                attempts,
                0,
                NOW,
                null,
                null,
                NOW);
    }

    private static AlertDelivery withAttempts(AlertDelivery row, int attempts) {
        return new AlertDelivery(
                row.id(),
                row.tenant(),
                row.eventId(),
                row.channelId(),
                row.kind(),
                row.status(),
                attempts,
                row.resendCount(),
                Instant.EPOCH,
                row.lastAttemptAt(),
                row.lastError(),
                row.createdAt());
    }

    private static final class Deliveries implements AlertDeliveryStore {

        private final List<AlertDelivery> rows = new ArrayList<>();

        @Override
        public void create(AlertDelivery delivery) {
            rows.add(delivery);
        }

        @Override
        public List<AlertDelivery> due(TenantId tenant, Instant now, int limit) {
            return rows.stream()
                    .filter(row -> row.status() == AlertDeliveryStatus.PENDING
                            && !row.nextAttemptAt().isAfter(now))
                    .toList();
        }

        @Override
        public Optional<AlertDelivery> find(TenantId tenant, UUID id) {
            return rows.stream().filter(row -> row.id().equals(id)).findFirst();
        }

        @Override
        public void update(AlertDelivery delivery) {
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).id().equals(delivery.id())) {
                    rows.set(i, delivery);
                }
            }
        }

        @Override
        public PageResult<AlertDelivery> page(TenantId tenant, PageRequest request) {
            return PageResult.of(List.copyOf(rows), rows.size(), request);
        }

        @Override
        public Summary summary(TenantId tenant) {
            List<AlertDelivery> visible =
                    rows.stream().filter(row -> row.tenant().equals(tenant)).toList();
            return new Summary(
                    visible.size(),
                    (int) visible.stream()
                            .filter(row -> row.status() == AlertDeliveryStatus.PENDING)
                            .count(),
                    (int) visible.stream()
                            .filter(row -> row.status() == AlertDeliveryStatus.SENT)
                            .count(),
                    (int) visible.stream()
                            .filter(row -> row.status() == AlertDeliveryStatus.DEAD)
                            .count());
        }
    }

    private static final class Channels implements AlertChannelStore {

        private boolean exists = true;

        @Override
        public PageResult<AlertChannel> page(TenantId tenant, String query, PageRequest request) {
            return PageResult.of(List.of(), 0, request);
        }

        @Override
        public Optional<AlertChannel> find(TenantId tenant, UUID id) {
            if (!exists) {
                return Optional.empty();
            }
            return Optional.of(new AlertChannel(
                    id,
                    TENANT,
                    "ops",
                    AlertChannelKind.WEBHOOK,
                    AlertChannelProvider.GENERIC,
                    "hooks.example.com",
                    new SealedSecret("sealed", 1),
                    true,
                    "operator",
                    NOW,
                    "operator",
                    NOW));
        }

        @Override
        public void create(AlertChannel channel) {}

        @Override
        public void update(AlertChannel channel) {}

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return false;
        }
    }

    private static final class Cipher implements AlertChannelCipher {

        @Override
        public SealedSecret seal(AlertChannelConfig config) {
            return new SealedSecret("sealed", 1);
        }

        @Override
        public AlertChannelConfig open(SealedSecret sealed) {
            return new AlertChannelConfig.Webhook(
                    "https://hooks.example.com/x", AlertChannelProvider.GENERIC, "secret", 5_000);
        }
    }

    private static final class NoStates implements AlertStateStore {

        @Override
        public List<AlertState> list(TenantId tenant, UUID ruleId) {
            return List.of();
        }

        @Override
        public void upsert(AlertState state) {}

        @Override
        public void delete(TenantId tenant, UUID ruleId, String targetKey) {}

        @Override
        public void append(AlertEvent event) {}

        @Override
        public Optional<Instant> lastFiringEventAt(TenantId tenant, UUID ruleId, String targetKey) {
            return Optional.empty();
        }

        @Override
        public Optional<AlertEvent> findEvent(TenantId tenant, UUID id) {
            return Optional.empty();
        }

        @Override
        public PageResult<AlertEvent> pageEvents(TenantId tenant, UUID ruleId, PageRequest request) {
            return PageResult.empty(request);
        }
    }

    private static final class NoRules implements AlertRuleStore {

        @Override
        public PageResult<AlertRule> page(TenantId tenant, PageRequest request) {
            return PageResult.empty(request);
        }

        @Override
        public Optional<AlertRule> find(TenantId tenant, UUID id) {
            return Optional.empty();
        }

        @Override
        public List<AlertRule> listEnabled(TenantId tenant) {
            return List.of();
        }

        @Override
        public void create(AlertRule rule) {}

        @Override
        public void update(AlertRule rule) {}

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return false;
        }

        @Override
        public boolean referencedByRules(TenantId tenant, UUID channelId) {
            return false;
        }

        @Override
        public void silence(TenantId tenant, UUID id, Instant silentUntil, String updatedBy, Instant now) {}

        @Override
        public Summary summary(TenantId tenant) {
            return new Summary(0, 0, 0, 0, 0);
        }
    }
}
