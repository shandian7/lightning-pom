package com.lightningpom.controlplane.pipeline;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.pipeline.PipelineTrigger;
import com.lightningpom.core.pipeline.PipelineTriggerKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.pipeline.PipelineTriggerStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.usecase.RunPipelineUseCase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Cron occurrence idempotency, lease ownership and one-shot misfire behavior. */
class PipelineCronSchedulerTest {

    private static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");
    private static final UnitOfWork DIRECT = new UnitOfWork() {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    };

    @Test
    void dueCronStartsWithTheScheduledOccurrenceAsIdempotencyKey() {
        PipelineTriggerStore triggers = mock(PipelineTriggerStore.class);
        RunPipelineUseCase runs = mock(RunPipelineUseCase.class);
        TenantStore tenants = mock(TenantStore.class);
        AuditRecorder audit = mock(AuditRecorder.class);
        PipelineTrigger trigger = trigger(NOW);
        when(triggers.dueCron(NOW, 64)).thenReturn(List.of(trigger));
        when(triggers.claimCron(eq(trigger.tenantId()), eq(trigger.id()), eq(NOW), eq(NOW), any(), any()))
                .thenReturn(true);
        when(triggers.completeCron(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(true);
        when(tenants.statusOf(any())).thenReturn(TenantStatus.ACTIVE);

        new PipelineCronScheduler(
                        triggers,
                        runs,
                        tenants,
                        audit,
                        DIRECT,
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        Duration.ofSeconds(60))
                .tick(NOW);

        verify(runs)
                .startAutomatic(
                        TenantId.parse(trigger.tenantId().toString()),
                        trigger.definitionId(),
                        PipelineTriggerSource.CRON,
                        "pipeline-cron:" + trigger.id(),
                        "cron:" + NOW.toEpochMilli(),
                        NOW);
        verify(audit, never()).append(any());
    }

    @Test
    void aLateOccurrenceIsSkippedAndAuditedOnce() {
        PipelineTriggerStore triggers = mock(PipelineTriggerStore.class);
        RunPipelineUseCase runs = mock(RunPipelineUseCase.class);
        TenantStore tenants = mock(TenantStore.class);
        AuditRecorder audit = mock(AuditRecorder.class);
        PipelineTrigger trigger = trigger(NOW.minusSeconds(120));
        when(triggers.dueCron(NOW, 64)).thenReturn(List.of(trigger));
        when(triggers.claimCron(
                        eq(trigger.tenantId()), eq(trigger.id()), eq(trigger.nextFireAt()), eq(NOW), any(), any()))
                .thenReturn(true);
        when(triggers.completeCron(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(true);
        when(tenants.statusOf(any())).thenReturn(TenantStatus.ACTIVE);

        new PipelineCronScheduler(
                        triggers,
                        runs,
                        tenants,
                        audit,
                        DIRECT,
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        Duration.ofSeconds(60))
                .tick(NOW);

        verify(runs, never()).startAutomatic(any(), any(), any(), any(), any(), any());
        verify(audit).append(any());
    }

    private static PipelineTrigger trigger(Instant fireAt) {
        return new PipelineTrigger(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                PipelineTriggerKind.CRON,
                "*/5 * * * *",
                "UTC",
                null,
                true,
                fireAt,
                null,
                null,
                0,
                null,
                null,
                fireAt,
                fireAt);
    }
}
