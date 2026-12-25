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
package com.lightningpom.observability.infra.jdbc.alert;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.observability.core.alert.AlertDelivery;
import com.lightningpom.observability.core.alert.AlertDeliveryKind;
import com.lightningpom.observability.core.alert.AlertDeliveryStatus;
import com.lightningpom.observability.core.alert.AlertDeliveryStore;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcAlertDeliveryStoreTest {

    private static final Instant AT = Instant.parse("2026-11-16T19:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void aDeliveryIsDueFoundUpdatedAndPaged(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("deliveries.db"))) {
            JdbcAlertDeliveryStore store = new JdbcAlertDeliveryStore(fixture.jdbc());
            AlertDelivery delivery = new AlertDelivery(
                    UUID.randomUUID(),
                    TENANT,
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    AlertDeliveryKind.ALERT,
                    AlertDeliveryStatus.PENDING,
                    0,
                    0,
                    AT,
                    null,
                    null,
                    AT);
            store.create(delivery);

            assertEquals(1, store.due(TENANT, AT, 10).size());
            assertTrue(store.due(TENANT, AT.minusSeconds(1), 10).isEmpty());
            assertEquals(1, store.page(TENANT, PageRequest.of(1, 20)).total());
            assertEquals(
                    delivery.id(),
                    store.find(TENANT, delivery.id()).orElseThrow().id());

            store.update(new AlertDelivery(
                    delivery.id(),
                    TENANT,
                    delivery.eventId(),
                    delivery.channelId(),
                    delivery.kind(),
                    AlertDeliveryStatus.SENT,
                    1,
                    0,
                    AT,
                    AT,
                    null,
                    AT));
            assertEquals(
                    AlertDeliveryStatus.SENT,
                    store.find(TENANT, delivery.id()).orElseThrow().status());
            assertTrue(store.due(TENANT, AT.plusSeconds(3600), 10).isEmpty());
        }
    }

    @Test
    void theSummaryCountsEachStatusAndStaysInsideTheTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("deliveries.db"))) {
            JdbcAlertDeliveryStore store = new JdbcAlertDeliveryStore(fixture.jdbc());
            TenantId elsewhere = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000ee"));
            store.create(delivery(TENANT, AlertDeliveryStatus.PENDING));
            store.create(delivery(TENANT, AlertDeliveryStatus.SENT));
            store.create(delivery(TENANT, AlertDeliveryStatus.DEAD));
            store.create(delivery(elsewhere, AlertDeliveryStatus.PENDING));

            assertEquals(new AlertDeliveryStore.Summary(3, 1, 1, 1), store.summary(TENANT));
            assertEquals(new AlertDeliveryStore.Summary(1, 1, 0, 0), store.summary(elsewhere));
        }
    }

    @Test
    void anEmptyQueueStillNamesEveryStatusAsZero(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("deliveries.db"))) {
            JdbcAlertDeliveryStore store = new JdbcAlertDeliveryStore(fixture.jdbc());

            assertEquals(new AlertDeliveryStore.Summary(0, 0, 0, 0), store.summary(TENANT));
        }
    }

    @Test
    void aTestRowHasNoEventAndIsStillListed(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("deliveries.db"))) {
            JdbcAlertDeliveryStore store = new JdbcAlertDeliveryStore(fixture.jdbc());
            store.create(new AlertDelivery(
                    UUID.randomUUID(),
                    TENANT,
                    null,
                    UUID.randomUUID(),
                    AlertDeliveryKind.TEST,
                    AlertDeliveryStatus.SENT,
                    1,
                    0,
                    AT,
                    AT,
                    null,
                    AT));
            assertEquals(1, store.page(TENANT, PageRequest.of(1, 20)).total());
        }
    }

    @Test
    void onlyADeadDeliveryCanBeRequeuedOnce(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("deliveries.db"))) {
            JdbcAlertDeliveryStore store = new JdbcAlertDeliveryStore(fixture.jdbc());
            AlertDelivery dead = delivery(TENANT, AlertDeliveryStatus.DEAD);
            store.create(dead);

            AlertDelivery requeued = new AlertDelivery(
                    dead.id(),
                    TENANT,
                    dead.eventId(),
                    dead.channelId(),
                    dead.kind(),
                    AlertDeliveryStatus.PENDING,
                    0,
                    1,
                    AT,
                    null,
                    null,
                    AT);
            assertTrue(store.resend(requeued));
            assertEquals(
                    AlertDeliveryStatus.PENDING,
                    store.find(TENANT, dead.id()).orElseThrow().status());
            assertFalse(store.resend(requeued), "the row is no longer dead after the first resend");
        }
    }

    private static AlertDelivery delivery(TenantId tenant, AlertDeliveryStatus status) {
        return new AlertDelivery(
                UUID.randomUUID(),
                tenant,
                UUID.randomUUID(),
                UUID.randomUUID(),
                AlertDeliveryKind.ALERT,
                status,
                0,
                0,
                AT,
                null,
                null,
                AT);
    }
}
