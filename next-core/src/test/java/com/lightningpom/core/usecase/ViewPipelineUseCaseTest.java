package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineQueueState;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunExecution;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ViewPipelineUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void crossTenantStatusRequiresBothMirrorsAndOutputRequiresItsOwnScope() {
        TenantId upstream = new TenantId(UUID.randomUUID());
        TenantId recipient = new TenantId(UUID.randomUUID());
        Principal caller = new Principal(UUID.randomUUID().toString(), recipient, Set.of(Role.OWNER));
        PipelineRun run = run(upstream);
        UUID upstreamDefinition = run.definitionId();
        UUID downstreamDefinition = UUID.randomUUID();
        PipelineGrant outbound = grant(
                upstream,
                recipient,
                PipelineGrant.Direction.OUTBOUND,
                upstreamDefinition,
                downstreamDefinition,
                Set.of(PipelineGrant.Scope.READ_STATUS));
        PipelineGrant inbound = grant(
                recipient,
                upstream,
                PipelineGrant.Direction.INBOUND,
                upstreamDefinition,
                downstreamDefinition,
                Set.of(PipelineGrant.Scope.READ_STATUS));
        RecordingAudit audit = new RecordingAudit();
        ViewPipelineUseCase view = view(run, outbound, inbound, audit);

        ViewPipelineUseCase.RunAccess access = view.runAccess(caller, recipient, run.id());

        assertTrue(access.crossTenant());
        assertFalse(access.outputsAllowed());
        assertEquals(List.of(ViewPipelineUseCase.GRANT_READ), audit.actions);
    }

    @Test
    void missingReadScopeDoesNotLeakTheForeignRun() {
        TenantId upstream = new TenantId(UUID.randomUUID());
        TenantId recipient = new TenantId(UUID.randomUUID());
        Principal caller = new Principal(UUID.randomUUID().toString(), recipient, Set.of(Role.OWNER));
        PipelineRun run = run(upstream);
        UUID upstreamDefinition = run.definitionId();
        UUID downstreamDefinition = UUID.randomUUID();
        PipelineGrant outbound = grant(
                upstream,
                recipient,
                PipelineGrant.Direction.OUTBOUND,
                upstreamDefinition,
                downstreamDefinition,
                Set.of(PipelineGrant.Scope.TRIGGER));
        PipelineGrant inbound = grant(
                recipient,
                upstream,
                PipelineGrant.Direction.INBOUND,
                upstreamDefinition,
                downstreamDefinition,
                Set.of(PipelineGrant.Scope.TRIGGER));

        assertThrows(
                PipelineNotFoundException.class,
                () -> view(run, outbound, inbound, new RecordingAudit()).runAccess(caller, recipient, run.id()));
    }

    @Test
    void expiredRevokedOrMissingMirrorsDoNotLeakTheForeignRun() {
        TenantId upstream = new TenantId(UUID.randomUUID());
        TenantId recipient = new TenantId(UUID.randomUUID());
        Principal caller = new Principal(UUID.randomUUID().toString(), recipient, Set.of(Role.OWNER));
        PipelineRun run = run(upstream);
        UUID upstreamDefinition = run.definitionId();
        UUID downstreamDefinition = UUID.randomUUID();
        PipelineGrant outbound = grant(
                upstream,
                recipient,
                PipelineGrant.Direction.OUTBOUND,
                upstreamDefinition,
                downstreamDefinition,
                Set.of(PipelineGrant.Scope.READ_STATUS),
                true,
                "approver",
                null);
        PipelineGrant inbound = grant(
                recipient,
                upstream,
                PipelineGrant.Direction.INBOUND,
                upstreamDefinition,
                downstreamDefinition,
                Set.of(PipelineGrant.Scope.READ_STATUS),
                true,
                "approver",
                null);

        assertThrows(
                PipelineNotFoundException.class,
                () -> view(run, null, inbound, new RecordingAudit()).runAccess(caller, recipient, run.id()));
        assertThrows(
                PipelineNotFoundException.class,
                () -> view(run, outbound, null, new RecordingAudit()).runAccess(caller, recipient, run.id()));
        assertThrows(
                PipelineNotFoundException.class,
                () -> view(run, expired(outbound), expired(inbound), new RecordingAudit())
                        .runAccess(caller, recipient, run.id()));
        assertThrows(
                PipelineNotFoundException.class,
                () -> view(run, revoked(outbound), revoked(inbound), new RecordingAudit())
                        .runAccess(caller, recipient, run.id()));
    }

    private static PipelineGrant expired(PipelineGrant grant) {
        return new PipelineGrant(
                grant.id(),
                grant.tenantId(),
                grant.direction(),
                grant.counterpartyTenantId(),
                grant.upstreamDefinitionId(),
                grant.downstreamDefinitionId(),
                grant.scopes(),
                grant.enabled(),
                NOW.minusSeconds(1),
                grant.createdBy(),
                grant.approvedBy(),
                grant.createdAt(),
                grant.updatedAt());
    }

    private static PipelineGrant revoked(PipelineGrant grant) {
        return new PipelineGrant(
                grant.id(),
                grant.tenantId(),
                grant.direction(),
                grant.counterpartyTenantId(),
                grant.upstreamDefinitionId(),
                grant.downstreamDefinitionId(),
                grant.scopes(),
                false,
                grant.expiresAt(),
                grant.createdBy(),
                grant.approvedBy(),
                grant.createdAt(),
                grant.updatedAt());
    }

    private static ViewPipelineUseCase view(
            PipelineRun run, PipelineGrant outbound, PipelineGrant inbound, AuditRecorder audit) {
        PipelineStore store = proxy(PipelineStore.class, (proxy, method, args) -> switch (method.getName()) {
            case "findRun" -> Optional.empty();
            case "findRunGlobally" -> Optional.of(run);
            default -> throw new UnsupportedOperationException(method.getName());
        });
        PipelineGrantStore grants = proxy(PipelineGrantStore.class, (proxy, method, args) -> switch (method.getName()) {
            case "findByUpstream" -> outbound == null ? List.of() : List.of(outbound);
            case "find" -> Optional.ofNullable(inbound);
            default -> throw new UnsupportedOperationException(method.getName());
        });
        return new ViewPipelineUseCase(
                store,
                grants,
                new PipelineFeatures(true, true, true, true, true, true, true, true, true, true, true),
                audit,
                CLOCK);
    }

    private static PipelineRun run(TenantId tenant) {
        UUID id = UUID.randomUUID();
        PipelineRunExecution execution = PipelineRunExecution.v2(
                        "definition:" + id, "{}", PipelineQueueState.WAITING, 5, NOW, NOW.plusSeconds(3600))
                .withRootRunId(id);
        return new PipelineRun(
                id,
                tenant.value(),
                UUID.randomUUID(),
                1,
                "{}",
                1,
                PipelineRunStatus.SUCCEEDED,
                PipelineTriggerSource.MANUAL,
                "owner",
                null,
                null,
                null,
                null,
                NOW,
                NOW,
                null,
                null,
                null,
                null,
                null,
                0,
                NOW,
                NOW,
                execution);
    }

    private static PipelineGrant grant(
            TenantId tenant,
            TenantId counterparty,
            PipelineGrant.Direction direction,
            UUID upstreamDefinition,
            UUID downstreamDefinition,
            Set<PipelineGrant.Scope> scopes) {
        return grant(
                tenant,
                counterparty,
                direction,
                upstreamDefinition,
                downstreamDefinition,
                scopes,
                true,
                "approver",
                null);
    }

    private static PipelineGrant grant(
            TenantId tenant,
            TenantId counterparty,
            PipelineGrant.Direction direction,
            UUID upstreamDefinition,
            UUID downstreamDefinition,
            Set<PipelineGrant.Scope> scopes,
            boolean enabled,
            String approvedBy,
            Instant expiresAt) {
        return new PipelineGrant(
                UUID.randomUUID(),
                tenant.value(),
                direction,
                counterparty.value(),
                upstreamDefinition,
                downstreamDefinition,
                scopes,
                enabled,
                expiresAt,
                "owner",
                approvedBy,
                NOW,
                NOW);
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
