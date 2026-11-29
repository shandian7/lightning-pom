package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.core.pipeline.PipelineConcurrencyPolicy;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineQueueItem;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ManagePipelineQuotaUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    private static final Principal ADMIN =
            new Principal(UUID.randomUUID().toString(), TenantId.STANDALONE, Set.of(Role.OWNER));

    @Test
    void manualAdmissionClaimsTheItemAndAuditsThePlatformActor() {
        Fixture fixture = new Fixture();
        UUID tenant = UUID.randomUUID();
        UUID run = UUID.randomUUID();
        PipelineQueueItem waiting = item(tenant, run, PipelineQueueItem.State.WAITING);
        fixture.queue.put(waiting.id(), waiting);

        PipelineQueueItem admitted = fixture.useCase.admit(ADMIN, waiting.id(), "capacity recovered", NOW);

        assertEquals(PipelineQueueItem.State.ADMITTED, admitted.state());
        assertEquals(List.of(ManagePipelineQuotaUseCase.ADMIT), fixture.audit.actions);
    }

    @Test
    void policyUpdatesRejectStaleVersions() {
        Fixture fixture = new Fixture();
        UUID tenant = UUID.randomUUID();
        PipelineConcurrencyPolicy current =
                PipelineConcurrencyPolicy.defaults(tenant, PipelineConcurrencyPolicy.Scope.TENANT, tenant.toString());
        fixture.policy = current;
        ManagePipelineQuotaUseCase.PolicyRequest request = new ManagePipelineQuotaUseCase.PolicyRequest(
                PipelineConcurrencyPolicy.Scope.TENANT, tenant.toString(), tenant.toString(), 5, 10, 2, 0);

        assertThrows(PipelineConflictException.class, () -> fixture.useCase.updatePolicy(ADMIN, request, NOW));
    }

    private static PipelineQueueItem item(UUID tenant, UUID run, PipelineQueueItem.State state) {
        return new PipelineQueueItem(
                UUID.randomUUID(),
                tenant,
                PipelineQueueItem.SubjectType.RUN,
                run,
                run,
                null,
                "definition:" + run,
                5,
                state,
                NOW,
                NOW.plusSeconds(3600),
                null,
                null,
                NOW,
                NOW);
    }

    private static final class Fixture {
        private final Map<UUID, PipelineQueueItem> queue = new HashMap<>();
        private PipelineConcurrencyPolicy policy;
        private final RecordingAudit audit = new RecordingAudit();
        private final ManagePipelineQuotaUseCase useCase;

        Fixture() {
            PipelineAdmissionStore admission = proxy(PipelineAdmissionStore.class, (proxy, method, args) -> {
                return switch (method.getName()) {
                    case "findQueueItemGlobally" -> Optional.ofNullable(queue.get((UUID) args[0]));
                    case "claimQueueItem" -> true;
                    case "admitQueueItem" -> {
                        PipelineQueueItem item = queue.get((UUID) args[1]);
                        queue.put(item.id(), withState(item, PipelineQueueItem.State.ADMITTED));
                        yield true;
                    }
                    case "admitSubject", "expireSubject" -> true;
                    case "findQueueItem" -> Optional.ofNullable(queue.get((UUID) args[1]));
                    case "findPolicy" -> policy == null ? Optional.empty() : Optional.of(policy);
                    default -> throw new UnsupportedOperationException(method.getName());
                };
            });
            PlatformAdminStore admins = proxy(PlatformAdminStore.class, (proxy, method, args) -> true);
            useCase = new ManagePipelineQuotaUseCase(admission, admins, audit, NoTransactionUnitOfWork.INSTANCE);
        }
    }

    private static PipelineQueueItem withState(PipelineQueueItem item, PipelineQueueItem.State state) {
        return new PipelineQueueItem(
                item.id(),
                item.tenantId(),
                item.subjectType(),
                item.subjectId(),
                item.runId(),
                item.stageRunId(),
                item.concurrencyKey(),
                item.priority(),
                state,
                item.queuedAt(),
                item.expiresAt(),
                null,
                null,
                item.createdAt(),
                item.updatedAt());
    }

    private static final class RecordingAudit implements AuditRecorder {
        private final List<String> actions = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            actions.add(event.action());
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

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }
}
