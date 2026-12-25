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
package com.lightningpom.core.saga;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The saga mechanism: committed forward steps are undone in reverse, and nothing is silently swallowed. */
class SagaCoordinatorTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-22T10:00:00Z"), ZoneOffset.UTC);

    private static final class MemoryStore implements SagaStore {
        private final Map<UUID, List<SagaStep>> rows = new HashMap<>();

        @Override
        public void append(SagaStep step) {
            rows.computeIfAbsent(step.sagaId(), _ -> new ArrayList<>()).add(step);
        }

        @Override
        public List<SagaStep> steps(UUID sagaId) {
            return rows.getOrDefault(sagaId, List.of());
        }
    }

    @Test
    void aFailedLaterStepCompensatesTheCommittedOnesInReverse() {
        MemoryStore store = new MemoryStore();
        List<String> order = new ArrayList<>();
        IllegalStateException cause = new IllegalStateException("peer refused");
        SagaCoordinator saga = new SagaCoordinator(store, CLOCK);
        UUID id = UUID.randomUUID();

        IllegalStateException thrown = assertThrows(
                IllegalStateException.class,
                () -> saga.run(
                        id,
                        List.of(
                                new SagaCoordinator.Action(
                                        "reserve", () -> order.add("reserve"), () -> order.add("release")),
                                new SagaCoordinator.Action(
                                        "file",
                                        () -> {
                                            order.add("file");
                                            throw cause;
                                        },
                                        () -> order.add("unfile")))));

        assertSame(cause, thrown, "the original failure is the answer, not the cleanup");
        assertEquals(List.of("reserve", "file", "release"), order, "only the committed step is undone");
        assertEquals(
                List.of("DONE:reserve", "COMPENSATED:reserve"),
                store.steps(id).stream()
                        .map(step -> step.state() + ":" + step.operation())
                        .toList());
    }

    @Test
    void aCompensationFailureIsRecordedAndSuppressedOnTheOriginalFailure() {
        MemoryStore store = new MemoryStore();
        SagaCoordinator saga = new SagaCoordinator(store, CLOCK);
        UUID id = UUID.randomUUID();
        IllegalStateException cleanup = new IllegalStateException("peer unreachable during undo");

        IllegalStateException thrown = assertThrows(
                IllegalStateException.class,
                () -> saga.run(
                        id,
                        List.of(
                                new SagaCoordinator.Action("first", () -> {}, () -> {
                                    throw cleanup;
                                }),
                                new SagaCoordinator.Action(
                                        "second",
                                        () -> {
                                            throw new IllegalStateException("second failed");
                                        },
                                        () -> {}))));

        assertEquals(1, thrown.getSuppressed().length);
        assertSame(cleanup, thrown.getSuppressed()[0]);
        assertEquals("COMPENSATION_FAILED", store.steps(id).get(1).state());
        assertEquals(2, saga.steps(id).size(), "the coordinator exposes the ledger it wrote");
    }

    @Test
    void allStepsCommitWithoutCompensation() {
        MemoryStore store = new MemoryStore();
        SagaCoordinator saga = new SagaCoordinator(store, CLOCK);
        UUID id = UUID.randomUUID();
        saga.run(
                id,
                List.of(
                        new SagaCoordinator.Action("first", () -> {}, () -> {}),
                        new SagaCoordinator.Action("second", () -> {}, () -> {})));
        assertEquals(
                List.of("DONE", "DONE"),
                store.steps(id).stream().map(SagaStep::state).toList());
    }
}
