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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The run a rerun starts from is read through the layer that carries the authorization.
 *
 * <p>Two things are pinned here: the run is read in the caller's own tenant, and a caller who may not run
 * pipelines is refused before the store is asked anything - otherwise the rerun route would answer "is there
 * such a run" to a caller the rerun itself would refuse.
 */
class ReadPipelineRerunSourceUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));
    private static final Instant NOW = Instant.parse("2026-12-03T09:00:00Z");

    @Test
    void theRunIsReadInTheCallersOwnTenant() {
        PipelineRun run = run(TENANT);
        List<UUID> tenants = new ArrayList<>();
        PipelineStore store = proxy(PipelineStore.class, (proxy, method, args) -> {
            if (!"findRun".equals(method.getName())) {
                throw new UnsupportedOperationException(method.getName());
            }
            tenants.add((UUID) args[0]);
            return run.tenantId().equals(args[0]) && run.id().equals(args[1]) ? Optional.of(run) : Optional.empty();
        });

        assertEquals(run, new ReadPipelineRerunSourceUseCase(store).read(OWNER, run.id()));
        assertEquals(List.of(TENANT.value()), tenants, "the tenant is the caller's, never one read out of a row");
    }

    @Test
    void aRunThatIsNotThereIsNotFound() {
        PipelineStore store = proxy(PipelineStore.class, (proxy, method, args) -> {
            if (!"findRun".equals(method.getName())) {
                throw new UnsupportedOperationException(method.getName());
            }
            return Optional.empty();
        });

        PipelineNotFoundException missing = assertThrows(
                PipelineNotFoundException.class,
                () -> new ReadPipelineRerunSourceUseCase(store).read(OWNER, UUID.randomUUID()));
        assertEquals("pipeline run not found", missing.getMessage());
    }

    @Test
    void aCallerWhoMayNotRunPipelinesIsRefusedBeforeTheStoreIsRead() {
        List<String> calls = new ArrayList<>();
        PipelineStore store = proxy(PipelineStore.class, (proxy, method, args) -> {
            calls.add(method.getName());
            return Optional.empty();
        });

        assertThrows(
                AuthorizationException.class,
                () -> new ReadPipelineRerunSourceUseCase(store).read(OBSERVER, UUID.randomUUID()));
        assertTrue(calls.isEmpty(), "the read is refused before it asks the store anything");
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
                PipelineRunStatus.FAILED,
                PipelineTriggerSource.MANUAL,
                "owner-1",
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

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }
}
