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
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.observability.core.alert.AlertDelivery;
import com.lightningpom.observability.core.alert.AlertDeliveryKind;
import com.lightningpom.observability.core.alert.AlertDeliveryStatus;
import com.lightningpom.observability.core.alert.AlertDeliveryStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** A resend is a repair of a dead delivery, not a way to bump a live one. */
class ResendAlertDeliveryUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OWNER = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    private static final Instant NOW = Instant.parse("2026-11-16T12:00:00Z");

    @Test
    void aDeadDeliveryGoesBackToPendingWithItsCounterIncremented() {
        Store store = new Store();
        AlertDelivery dead = store.add(AlertDeliveryStatus.DEAD);

        AlertDelivery reset = useCase(store).resend(OWNER, TENANT, dead.id(), NOW);

        assertEquals(AlertDeliveryStatus.PENDING, reset.status());
        assertEquals(1, reset.resendCount());
        assertEquals(reset, store.find(TENANT, dead.id()).orElseThrow());
    }

    @Test
    void aDeliveryThatIsStillLiveOrAlreadySentCannotBeResent() {
        Store store = new Store();
        AlertDelivery pending = store.add(AlertDeliveryStatus.PENDING);
        AlertDelivery sent = store.add(AlertDeliveryStatus.SENT);

        ResendAlertDeliveryUseCase useCase = useCase(store);
        assertThrows(IllegalArgumentException.class, () -> useCase.resend(OWNER, TENANT, pending.id(), NOW));
        assertThrows(IllegalArgumentException.class, () -> useCase.resend(OWNER, TENANT, sent.id(), NOW));
        assertEquals(
                AlertDeliveryStatus.PENDING,
                store.find(TENANT, pending.id()).orElseThrow().status());
        assertEquals(
                AlertDeliveryStatus.SENT,
                store.find(TENANT, sent.id()).orElseThrow().status());
        assertEquals(0, store.find(TENANT, sent.id()).orElseThrow().resendCount());
    }

    private static ResendAlertDeliveryUseCase useCase(Store store) {
        return new ResendAlertDeliveryUseCase(store, new RecordingAudit(), new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                return work.get();
            }
        });
    }

    private static final class Store implements AlertDeliveryStore {
        private final List<AlertDelivery> rows = new ArrayList<>();

        AlertDelivery add(AlertDeliveryStatus status) {
            AlertDelivery row = new AlertDelivery(
                    UUID.randomUUID(),
                    TENANT,
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    AlertDeliveryKind.ALERT,
                    status,
                    status == AlertDeliveryStatus.DEAD ? 3 : 0,
                    0,
                    NOW,
                    null,
                    status == AlertDeliveryStatus.DEAD ? "channel refused" : null,
                    NOW);
            rows.add(row);
            return row;
        }

        @Override
        public void create(AlertDelivery delivery) {
            rows.add(delivery);
        }

        @Override
        public List<AlertDelivery> due(TenantId tenant, Instant now, int limit) {
            return List.of();
        }

        @Override
        public Optional<AlertDelivery> find(TenantId tenant, UUID id) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.id().equals(id))
                    .findFirst();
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
            return new Summary(rows.size(), 0, 0, 0);
        }
    }
}
