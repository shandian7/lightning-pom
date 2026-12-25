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
package com.lightningpom.platform.infra.jdbc.alert;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.alert.AlertChannelTakenException;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcAlertChannelStoreTest {

    private static final Instant AT = Instant.parse("2026-11-16T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void aChannelRoundTripsWithinItsTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("channels.db"))) {
            JdbcAlertChannelStore store = new JdbcAlertChannelStore(fixture.jdbc());
            AlertChannel channel = channel(TENANT, "ops-webhook", "sealed-1");
            store.create(channel);

            AlertChannel read = store.find(TENANT, channel.id()).orElseThrow();
            assertEquals("ops-webhook", read.name());
            assertEquals(AlertChannelKind.WEBHOOK, read.kind());
            assertEquals(AlertChannelProvider.DINGTALK, read.provider());
            assertEquals("hooks.example.com", read.endpointHint());
            assertEquals("sealed-1", read.config().ciphertext());
            assertEquals(1, read.config().keyVersion());
            assertTrue(read.enabled());
            assertEquals(AT, read.updatedAt());
            assertEquals(1, store.page(TENANT, null, PageRequest.of(1, 20)).total());
            assertTrue(store.find(new TenantId(UUID.randomUUID()), channel.id()).isEmpty());
        }
    }

    /** The witness ConstraintIndexInventoryTest names for uq_alert_channel_name. */
    @Test
    void oneNamePerTenantOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("channels.db"))) {
            JdbcAlertChannelStore store = new JdbcAlertChannelStore(fixture.jdbc());
            store.create(channel(TENANT, "ops-webhook", "sealed-1"));

            assertThrows(
                    AlertChannelTakenException.class, () -> store.create(channel(TENANT, "ops-webhook", "sealed-2")));

            TenantId other = new TenantId(UUID.randomUUID());
            store.create(channel(other, "ops-webhook", "sealed-3"));
            assertEquals(1, store.page(TENANT, null, PageRequest.of(1, 20)).total());
            assertEquals(1, store.page(other, null, PageRequest.of(1, 20)).total());
        }
    }

    @Test
    void anUpdateReplacesTheWholeRowAndADeleteOnlyReachesItsTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("channels.db"))) {
            JdbcAlertChannelStore store = new JdbcAlertChannelStore(fixture.jdbc());
            AlertChannel channel = channel(TENANT, "ops-webhook", "sealed-1");
            store.create(channel);

            AlertChannel updated = new AlertChannel(
                    channel.id(),
                    TENANT,
                    "ops-webhook-2",
                    channel.kind(),
                    channel.provider(),
                    "hooks2.example.com",
                    new SealedSecret("sealed-2", 2),
                    false,
                    channel.createdBy(),
                    channel.createdAt(),
                    "operator-2",
                    AT.plusSeconds(60));
            store.update(updated);
            AlertChannel read = store.find(TENANT, channel.id()).orElseThrow();
            assertEquals("ops-webhook-2", read.name());
            assertEquals("sealed-2", read.config().ciphertext());
            assertEquals(2, read.config().keyVersion());
            assertFalse(read.enabled());
            assertEquals("operator-2", read.updatedBy());

            assertFalse(store.delete(new TenantId(UUID.randomUUID()), channel.id()));
            assertTrue(store.delete(TENANT, channel.id()));
            assertTrue(store.find(TENANT, channel.id()).isEmpty());
        }
    }

    @Test
    void thePageIsOrderedAndCounted(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("channels.db"))) {
            JdbcAlertChannelStore store = new JdbcAlertChannelStore(fixture.jdbc());
            store.create(channel(TENANT, "b-channel", "sealed-b"));
            store.create(channel(TENANT, "a-channel", "sealed-a"));
            store.create(channel(TENANT, "c-channel", "sealed-c"));

            var first = store.page(TENANT, null, PageRequest.of(1, 2));
            assertEquals(3, first.total());
            assertEquals(2, first.pages());
            assertEquals(
                    List.of("a-channel", "b-channel"),
                    first.records().stream().map(AlertChannel::name).toList());
            var second = store.page(TENANT, null, PageRequest.of(2, 2));
            assertEquals(1, second.records().size());
            assertEquals("c-channel", second.records().getFirst().name());
        }
    }

    @Test
    void anUpdateCannotTakeAnotherChannelsName(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("channels.db"))) {
            JdbcAlertChannelStore store = new JdbcAlertChannelStore(fixture.jdbc());
            AlertChannel first = channel(TENANT, "first", "sealed-1");
            store.create(first);
            store.create(channel(TENANT, "second", "sealed-2"));

            AlertChannel renamed = new AlertChannel(
                    first.id(),
                    TENANT,
                    "second",
                    first.kind(),
                    first.provider(),
                    first.endpointHint(),
                    first.config(),
                    true,
                    first.createdBy(),
                    first.createdAt(),
                    first.updatedBy(),
                    first.updatedAt());
            assertThrows(AlertChannelTakenException.class, () -> store.update(renamed));
        }
    }

    private static AlertChannel channel(TenantId tenant, String name, String ciphertext) {
        return new AlertChannel(
                UUID.randomUUID(),
                tenant,
                name,
                AlertChannelKind.WEBHOOK,
                AlertChannelProvider.DINGTALK,
                "hooks.example.com",
                new SealedSecret(ciphertext, 1),
                true,
                "operator",
                AT,
                "operator",
                AT);
    }
}
