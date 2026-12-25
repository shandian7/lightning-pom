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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineIdempotencyConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageNotRetryableException;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRetryAccepted;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRetryRequest;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RetryPipelineStageUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
    private static final Principal CALLER = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));

    @Test
    void resetsTheTargetItsInstancesAndDescendantsThenReplaysTheSameRequest() {
        Fixture fixture =
                new Fixture(PipelineRunStatus.FAILED, PipelineStageStatus.FAILED, PipelineStageStatus.SKIPPED);
        PipelineStageRun other = fixture.aggregate("other", PipelineStageStatus.FAILED, null, "");
        fixture.rows.add(other);

        PipelineStageRetryAccepted accepted = fixture.retry(fixture.target.id(), null, null, "retry-1");

        assertEquals(2, accepted.attempt());
        assertEquals(PipelineStageStatus.QUEUED, fixture.resets.get(fixture.target.id()));
        assertEquals(PipelineStageStatus.QUEUED, fixture.resets.get(fixture.instance.id()));
        assertEquals(PipelineStageStatus.PENDING, fixture.resets.get(fixture.descendant.id()));
        assertTrue(fixture.reopened);
        assertEquals(List.of("pipeline.run.retry.stage"), fixture.auditActions);
        int resetCount = fixture.resets.size();

        assertEquals(accepted, fixture.retry(fixture.target.id(), null, null, "retry-1"));
        assertEquals(resetCount, fixture.resets.size());
        assertThrows(
                PipelineIdempotencyConflictException.class, () -> fixture.retry(other.id(), null, null, "retry-1"));
    }

    @Test
    void retriesOneInstanceWithoutReopeningAnActiveRun() {
        Fixture fixture =
                new Fixture(PipelineRunStatus.RUNNING, PipelineStageStatus.FAILED, PipelineStageStatus.SUCCEEDED);
        fixture.rows.clear();
        fixture.rows.add(fixture.instance);
        fixture.rows.add(fixture.target);
        fixture.definitions = List.of(definition("target", List.of()));

        fixture.retry(fixture.instance.id(), "instance-1", "", "retry-instance");

        assertEquals(PipelineStageStatus.QUEUED, fixture.resets.get(fixture.instance.id()));
        assertEquals(PipelineStageStatus.RUNNING, fixture.resets.get(fixture.target.id()));
        assertFalse(fixture.reopened);
    }

    @Test
    void refusesNonTerminalStagesPausedRunsAndActiveDescendants() {
        Fixture nonTerminal =
                new Fixture(PipelineRunStatus.FAILED, PipelineStageStatus.RUNNING, PipelineStageStatus.SKIPPED);
        assertThrows(
                PipelineStageNotRetryableException.class,
                () -> nonTerminal.retry(nonTerminal.target.id(), null, null, "retry"));

        Fixture paused = new Fixture(PipelineRunStatus.PAUSED, PipelineStageStatus.FAILED, PipelineStageStatus.SKIPPED);
        assertThrows(
                PipelineStageNotRetryableException.class, () -> paused.retry(paused.target.id(), null, null, "retry"));

        Fixture activeDescendant =
                new Fixture(PipelineRunStatus.FAILED, PipelineStageStatus.FAILED, PipelineStageStatus.RUNNING);
        assertThrows(
                PipelineStageNotRetryableException.class,
                () -> activeDescendant.retry(activeDescendant.target.id(), null, null, "retry"));

        Fixture activeInstance =
                new Fixture(PipelineRunStatus.FAILED, PipelineStageStatus.FAILED, PipelineStageStatus.SKIPPED);
        activeInstance.rows.remove(activeInstance.instance);
        activeInstance.rows.add(activeInstance.aggregate(
                "active-instance", PipelineStageStatus.RUNNING, activeInstance.target.id(), "active"));
        assertThrows(
                PipelineStageNotRetryableException.class,
                () -> activeInstance.retry(activeInstance.target.id(), null, null, "retry"));
    }

    @Test
    void refusesMismatchedSelectorsAttemptRowsAndMissingParents() {
        Fixture fixture =
                new Fixture(PipelineRunStatus.FAILED, PipelineStageStatus.FAILED, PipelineStageStatus.SKIPPED);
        assertThrows(
                PipelineStageNotRetryableException.class,
                () -> fixture.retry(fixture.target.id(), "wrong", null, "retry"));
        assertThrows(
                PipelineStageNotRetryableException.class,
                () -> fixture.retry(fixture.target.id(), null, "wrong", "retry"));
        assertThrows(PipelineNotFoundException.class, () -> fixture.retry(UUID.randomUUID(), null, null, "retry"));

        PipelineStageRun attempt = fixture.attempt(fixture.target.id());
        fixture.rows.add(attempt);
        assertThrows(PipelineStageNotRetryableException.class, () -> fixture.retry(attempt.id(), null, null, "retry"));

        Fixture missingParent =
                new Fixture(PipelineRunStatus.RUNNING, PipelineStageStatus.FAILED, PipelineStageStatus.SKIPPED);
        missingParent.rows.clear();
        missingParent.rows.add(missingParent.instance);
        missingParent.definitions = List.of(definition("target", List.of()));
        assertThrows(
                PipelineNotFoundException.class,
                () -> missingParent.retry(missingParent.instance.id(), "instance-1", "", "retry"));
    }

    @Test
    void refusesFailedCreateReopenAndResetOperations() {
        Fixture createFailure =
                new Fixture(PipelineRunStatus.FAILED, PipelineStageStatus.FAILED, PipelineStageStatus.SKIPPED);
        createFailure.createWorks = false;
        assertThrows(
                PipelineStageNotRetryableException.class,
                () -> createFailure.retry(createFailure.target.id(), null, null, "retry"));

        Fixture reopenFailure =
                new Fixture(PipelineRunStatus.FAILED, PipelineStageStatus.FAILED, PipelineStageStatus.SKIPPED);
        reopenFailure.reopenWorks = false;
        assertThrows(
                PipelineStageNotRetryableException.class,
                () -> reopenFailure.retry(reopenFailure.target.id(), null, null, "retry"));

        Fixture resetFailure =
                new Fixture(PipelineRunStatus.FAILED, PipelineStageStatus.FAILED, PipelineStageStatus.SKIPPED);
        resetFailure.resetWorks = false;
        assertThrows(
                PipelineStageNotRetryableException.class,
                () -> resetFailure.retry(resetFailure.target.id(), null, null, "retry"));
    }

    @Test
    void rejectsV1RunsAndMissingIdempotencyKeys() {
        Fixture fixture =
                new Fixture(PipelineRunStatus.FAILED, PipelineStageStatus.FAILED, PipelineStageStatus.SKIPPED);
        fixture.run = run(PipelineRunStatus.FAILED, PipelineRunExecution.v1Defaults(), fixture.run.id());
        assertThrows(
                PipelineStageNotRetryableException.class,
                () -> fixture.retry(fixture.target.id(), null, null, "retry"));
        fixture.run = run(
                PipelineRunStatus.FAILED,
                PipelineRunExecution.v2("key", "{}", PipelineQueueState.WAITING, 5, NOW, null),
                fixture.run.id());
        assertThrows(
                PipelineStageNotRetryableException.class, () -> fixture.retry(fixture.target.id(), null, null, " "));
    }

    private static PipelineStageSnapshot definition(String key, List<String> dependencies) {
        PipelineStageSnapshot stage = new PipelineStageSnapshot(
                key,
                PipelineStageKind.BUILD,
                0,
                1,
                PipelineStageConfig.build(UUID.randomUUID()),
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                dependencies.stream()
                        .map(dependency -> new com.lightningpom.core.pipeline.PipelineDependency(dependency, "SUCCESS"))
                        .toList(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, null, null, null, List.of(), null, null));
        return stage;
    }

    private static PipelineRun run(PipelineRunStatus status, PipelineRunExecution execution) {
        return run(status, execution, UUID.randomUUID());
    }

    private static PipelineRun run(PipelineRunStatus status, PipelineRunExecution execution, UUID id) {
        return new PipelineRun(
                id,
                TENANT.value(),
                UUID.randomUUID(),
                1,
                "{}",
                1,
                status,
                PipelineTriggerSource.MANUAL,
                CALLER.id(),
                null,
                null,
                null,
                null,
                NOW,
                status.isTerminal() ? NOW : null,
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

    private static final class Fixture {
        private final List<PipelineStageRun> rows = new ArrayList<>();
        private final Map<UUID, PipelineStageStatus> resets = new LinkedHashMap<>();
        private final Map<String, PipelineStageRetryRequest> requests = new LinkedHashMap<>();
        private final List<String> auditActions = new ArrayList<>();
        private PipelineRun run;
        private List<PipelineStageSnapshot> definitions;
        private final PipelineStageRun target;
        private final PipelineStageRun descendant;
        private final PipelineStageRun instance;
        private boolean createWorks = true;
        private boolean reopenWorks = true;
        private boolean resetWorks = true;
        private boolean reopened;
        private final RetryPipelineStageUseCase useCase;

        private Fixture(
                PipelineRunStatus runStatus, PipelineStageStatus targetStatus, PipelineStageStatus descendantStatus) {
            run = run(runStatus, PipelineRunExecution.v2("key", "{}", PipelineQueueState.WAITING, 5, NOW, null));
            target = aggregate("target", targetStatus, null, "");
            descendant = aggregate("descendant", descendantStatus, null, "");
            instance = aggregate("instance", PipelineStageStatus.SUCCEEDED, target.id(), "instance-1");
            rows.addAll(List.of(target, descendant, instance));
            definitions = List.of(definition("target", List.of()), definition("descendant", List.of("target")));
            PipelineStore store = proxy(PipelineStore.class, (proxy, method, args) -> switch (method.getName()) {
                case "findRun" -> Optional.of(run);
                case "findStage" ->
                    rows.stream().filter(row -> row.id().equals(args[1])).findFirst();
                case "stages" -> List.copyOf(rows);
                case "runStageSnapshots" -> definitions;
                case "findStageRetryRequest" -> Optional.ofNullable(requests.get((String) args[2]));
                case "createStageRetryRequest" -> {
                    PipelineStageRetryRequest request = (PipelineStageRetryRequest) args[0];
                    if (createWorks) {
                        requests.put(request.idempotencyKey(), request);
                    }
                    yield createWorks;
                }
                case "reopenRunForStageRetry" -> {
                    reopened = reopenWorks;
                    yield reopenWorks;
                }
                case "resetStageForRetry" -> {
                    if (resetWorks) {
                        resets.put((UUID) args[2], (PipelineStageStatus) args[4]);
                    }
                    yield resetWorks;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            });
            AuditRecorder audit = proxy(AuditRecorder.class, (proxy, method, args) -> {
                if (method.getName().equals("append")) {
                    auditActions.add(((AuditEvent) args[0]).action());
                }
                return null;
            });
            useCase = new RetryPipelineStageUseCase(
                    store, store, audit, NoTransactionUnitOfWork.INSTANCE, Duration.ofSeconds(90));
        }

        private PipelineStageRetryAccepted retry(UUID stageId, String instanceKey, String targetKey, String key) {
            return useCase.retry(CALLER, TENANT, run.id(), stageId, instanceKey, targetKey, key, NOW);
        }

        private PipelineStageRun aggregate(String key, PipelineStageStatus status, UUID parent, String instanceKey) {
            return PipelineStageRun.aggregate(
                    TENANT.value(),
                    run.id(),
                    key,
                    status,
                    NOW,
                    new PipelineStageExecution(
                            instanceKey,
                            0,
                            "{}",
                            1,
                            1,
                            null,
                            null,
                            PipelineStageRowRole.AGGREGATE,
                            null,
                            parent,
                            null,
                            null,
                            null,
                            "{}",
                            null,
                            PipelineQueueState.WAITING,
                            5,
                            null,
                            null,
                            null,
                            null));
        }

        private PipelineStageRun attempt(UUID aggregateId) {
            return new PipelineStageRun(
                    UUID.randomUUID(),
                    TENANT.value(),
                    run.id(),
                    null,
                    "target",
                    1,
                    "",
                    null,
                    null,
                    PipelineStageStatus.RUNNING,
                    1,
                    "{}",
                    "{}",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    1,
                    0,
                    0,
                    false,
                    0,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    NOW,
                    null,
                    NOW,
                    NOW,
                    new PipelineStageExecution(
                            "",
                            0,
                            "{}",
                            1,
                            1,
                            null,
                            null,
                            PipelineStageRowRole.ATTEMPT,
                            aggregateId,
                            null,
                            null,
                            null,
                            null,
                            "{}",
                            null,
                            PipelineQueueState.WAITING,
                            5,
                            null,
                            null,
                            null,
                            null));
        }
    }

    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
