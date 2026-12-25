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
package com.lightningpom.pipeline.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineHookRateLimitException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.pipeline.core.build.BuildHookSignature;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineHookReplayException;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunCreation;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerKind;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ReceivePipelineHookUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");
    private static final String SECRET = "hook-secret";
    private static final String BODY = "{\"event\":\"push\"}";

    @Test
    void aSignedDeliveryStartsOneAutomaticRunWithAStableIdempotencyKey() {
        Fixture fixture = new Fixture(true, true, false, TenantStatus.ACTIVE);
        long timestamp = NOW.getEpochSecond();
        String signature = BuildHookSignature.sign(SECRET, timestamp, BODY);

        PipelineStartResult result = fixture.useCase.receive(
                fixture.trigger.id(), Long.toString(timestamp), signature, "event-1", BODY, NOW);

        assertEquals(PipelineTriggerSource.HOOK, result.run().triggerSource());
        assertEquals("pipeline-hook:" + fixture.trigger.id(), result.run().triggeredBy());
        assertEquals(result.run().idempotencyKey(), fixture.idempotencyKey.get());
        assertEquals(1, fixture.reserveCalls.get());
        assertEquals(1, fixture.claimCalls.get());
        assertEquals(0, fixture.releaseCalls.get());
    }

    @Test
    void replayRateLimitAndDownstreamFailureHaveDistinctRefusalsAndRefunds() {
        Fixture replay = new Fixture(false, true, false, TenantStatus.ACTIVE);
        long timestamp = NOW.getEpochSecond();
        String signature = BuildHookSignature.sign(SECRET, timestamp, BODY);
        assertThrows(
                PipelineHookReplayException.class,
                () -> replay.useCase.receive(
                        replay.trigger.id(), Long.toString(timestamp), signature, "event-1", BODY, NOW));
        assertEquals(0, replay.claimCalls.get());

        Fixture limited = new Fixture(true, false, false, TenantStatus.ACTIVE);
        assertThrows(
                PipelineHookRateLimitException.class,
                () -> limited.useCase.receive(
                        limited.trigger.id(), Long.toString(timestamp), signature, "event-2", BODY, NOW));
        assertEquals(1, limited.releaseCalls.get());

        Fixture failed = new Fixture(true, true, true, TenantStatus.ACTIVE);
        assertThrows(
                PipelineConflictException.class,
                () -> failed.useCase.receive(
                        failed.trigger.id(), Long.toString(timestamp), signature, "event-3", BODY, NOW));
        assertEquals(1, failed.releaseCalls.get());
    }

    @Test
    void missingDisabledSuspendedAndUnsignedHooksAreRejectedBeforeStartingARun() {
        long timestamp = NOW.getEpochSecond();
        String signature = BuildHookSignature.sign(SECRET, timestamp, BODY);
        Fixture disabled = new Fixture(true, true, false, TenantStatus.ACTIVE);
        disabled.trigger = disabled.trigger(disabled.trigger.definitionId(), false);
        assertThrows(
                PipelineNotFoundException.class,
                () -> disabled.useCase.receive(
                        disabled.trigger.id(), Long.toString(timestamp), signature, "event-1", BODY, NOW));

        Fixture suspended = new Fixture(true, true, false, TenantStatus.SUSPENDED);
        assertThrows(
                PipelineNotFoundException.class,
                () -> suspended.useCase.receive(
                        suspended.trigger.id(), Long.toString(timestamp), signature, "event-1", BODY, NOW));

        Fixture missing = new Fixture(true, true, false, TenantStatus.ACTIVE);
        assertThrows(
                PipelineNotFoundException.class,
                () -> missing.useCase.receive(
                        UUID.randomUUID(), Long.toString(timestamp), signature, "event-1", BODY, NOW));

        Fixture unsigned = new Fixture(true, true, false, TenantStatus.ACTIVE);
        assertThrows(
                IllegalArgumentException.class,
                () -> unsigned.useCase.receive(
                        unsigned.trigger.id(), Long.toString(timestamp), "sha256=not-hex", "event-1", BODY, NOW));
        assertEquals(0, unsigned.reserveCalls.get());
    }

    private static final class Fixture {
        private final AtomicInteger reserveCalls = new AtomicInteger();
        private final AtomicInteger claimCalls = new AtomicInteger();
        private final AtomicInteger releaseCalls = new AtomicInteger();
        private final AtomicReference<String> idempotencyKey = new AtomicReference<>();
        private PipelineTrigger trigger;
        private final ReceivePipelineHookUseCase useCase;

        private Fixture(boolean reserve, boolean claim, boolean failRun, TenantStatus tenantStatus) {
            PipelineDefinition definition = definition();
            trigger = trigger(definition.id(), true);
            PipelineTriggerStore triggers =
                    proxy(PipelineTriggerStore.class, (proxy, method, args) -> switch (method.getName()) {
                        case "findHook" -> args[0].equals(trigger.id()) ? Optional.of(trigger) : Optional.empty();
                        case "reserveHookRequest" -> {
                            idempotencyKey.set((String) args[2]);
                            reserveCalls.incrementAndGet();
                            yield reserve;
                        }
                        case "claimHook" -> {
                            claimCalls.incrementAndGet();
                            yield claim;
                        }
                        case "releaseHookRequest" -> {
                            releaseCalls.incrementAndGet();
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            BuildHookCipher cipher = proxy(BuildHookCipher.class, (proxy, method, args) -> SECRET);
            TenantStore tenants = proxy(TenantStore.class, (proxy, method, args) -> tenantStatus);
            PipelineStore store = proxy(PipelineStore.class, (proxy, method, args) -> switch (method.getName()) {
                case "findDefinition" -> Optional.of(definition);
                case "findRunByIdempotency" -> Optional.empty();
                case "activeRun" -> Optional.empty();
                case "createRun" -> {
                    if (failRun) {
                        throw new PipelineConflictException("active run", null);
                    }
                    yield new PipelineRunCreation((PipelineRun) args[1], false);
                }
                default -> throw new UnsupportedOperationException(method.getName());
            });
            AuditRecorder audit = proxy(AuditRecorder.class, (proxy, method, args) -> null);
            RunPipelineUseCase runs = new RunPipelineUseCase(RunPipelineDeps.minimal(
                    store,
                    store,
                    store,
                    new PipelineValidator(null, null, null, null, null, null),
                    audit,
                    NoTransactionUnitOfWork.INSTANCE,
                    Duration.ofSeconds(60),
                    Duration.ofSeconds(60)));
            useCase = new ReceivePipelineHookUseCase(triggers, cipher, tenants, runs);
        }

        private PipelineTrigger trigger(UUID definitionId, boolean enabled) {
            return new PipelineTrigger(
                    UUID.randomUUID(),
                    TENANT.value(),
                    definitionId,
                    PipelineTriggerKind.HOOK,
                    null,
                    null,
                    new SealedSecret(SECRET, 1),
                    enabled,
                    null,
                    null,
                    null,
                    0,
                    null,
                    null,
                    NOW,
                    NOW);
        }
    }

    private static PipelineDefinition definition() {
        UUID definitionId = UUID.randomUUID();
        PipelineStageConfig config = PipelineStageConfig.approval(List.of(UUID.randomUUID()), 60, "FAIL");
        PipelineStageDefinition stage = new PipelineStageDefinition(
                UUID.randomUUID(),
                TENANT.value(),
                definitionId,
                "approval",
                PipelineStageKind.APPROVAL,
                0,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                NOW,
                NOW);
        return new PipelineDefinition(
                definitionId,
                TENANT.value(),
                "pipeline",
                "",
                true,
                1,
                1,
                "hook",
                NOW,
                "hook",
                NOW,
                null,
                List.of(stage));
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
