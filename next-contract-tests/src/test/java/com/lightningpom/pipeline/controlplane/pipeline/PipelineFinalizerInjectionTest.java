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
package com.lightningpom.pipeline.controlplane.pipeline;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;

import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.client.CommandRunStore;
import com.lightningpom.pipeline.client.RunScriptUseCase;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.StartBuildRunUseCase;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Guards the late injection boundary between Spring's method wiring and the finalizer built in the constructor. */
class PipelineFinalizerInjectionTest {

    @Test
    void finalizerResolvesTheOutboxInjectedAfterConstruction() throws Exception {
        PipelineExecutor executor = executor();

        Field finalizerField = PipelineExecutor.class.getDeclaredField("finalizer");
        finalizerField.setAccessible(true);
        PipelineRunFinalizer finalizer = (PipelineRunFinalizer) finalizerField.get(executor);
        Field outboxField = PipelineRunFinalizer.class.getDeclaredField("chainOutbox");
        outboxField.setAccessible(true);

        @SuppressWarnings("unchecked")
        Supplier<PipelineChainOutbox> supplier = (Supplier<PipelineChainOutbox>) outboxField.get(finalizer);

        PipelineChainOutbox outbox = mock(PipelineChainOutbox.class);
        executor.configureChains(outbox);

        assertSame(outbox, supplier.get(), "the finalizer must read the outbox injected after construction");
    }

    private static PipelineExecutor executor() {
        return new PipelineExecutor(
                mock(PipelineStore.class),
                mock(PipelineApprovalStore.class),
                mock(UnitOfWork.class),
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
                "instance",
                Duration.ofSeconds(90),
                Duration.ofSeconds(15),
                new PipelineExecutionIdentity(),
                mock(PipelineLogSink.class),
                mock(PipelineFiles.class),
                mock(PipelineMetrics.class),
                mock(PipelineCancellationDispatcher.class),
                mock(PipelineValidator.class),
                mock(BuildConfigStore.class),
                mock(GitRepositoryStore.class),
                mock(ScriptStore.class),
                mock(BuildRunStore.class),
                mock(BuildGateway.class),
                mock(StartBuildRunUseCase.class),
                mock(RunScriptUseCase.class),
                mock(CommandRunStore.class),
                mock(StartBuildReleaseUseCase.class),
                mock(BuildReleaseStore.class),
                mock(AlertChannelStore.class),
                mock(AlertChannelCipher.class),
                mock(AlertChannelSender.class),
                mock(AuditRecorder.class));
    }
}
