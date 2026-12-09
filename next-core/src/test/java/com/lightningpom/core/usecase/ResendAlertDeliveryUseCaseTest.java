package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertDelivery;
import com.lightningpom.core.alert.AlertDeliveryKind;
import com.lightningpom.core.alert.AlertDeliveryStatus;
import com.lightningpom.core.alert.AlertDeliveryStore;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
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

    private static final class RecordingAudit implements AuditRecorder {
        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
