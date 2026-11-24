package com.lightningpom.infra.jdbc.alert;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertDelivery;
import com.lightningpom.core.alert.AlertDeliveryKind;
import com.lightningpom.core.alert.AlertDeliveryStatus;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.infra.jdbc.SqliteFixture;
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
}
