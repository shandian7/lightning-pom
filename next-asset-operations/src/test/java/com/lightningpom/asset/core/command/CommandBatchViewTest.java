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
package com.lightningpom.asset.core.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CommandBatchViewTest {

    private static final Instant NOW = Instant.parse("2026-11-20T00:00:00Z");
    private static final UUID BATCH = UUID.randomUUID();
    private static final AgentId AGENT = new AgentId(UUID.randomUUID());

    private static CommandBatch batch(boolean cancelled) {
        return new CommandBatch(
                BATCH,
                TenantId.STANDALONE,
                UUID.randomUUID(),
                "actor",
                2,
                2,
                60_000L,
                cancelled,
                NOW,
                Map.of(),
                Map.of(),
                null,
                null);
    }

    private static CommandBatchTargetView target(String state) {
        return new CommandBatchTargetView(AGENT.value().toString(), null, state, null);
    }

    @Test
    void anyRunningOrQueuedTargetKeepsTheBatchRunning() {
        assertEquals(
                "RUNNING",
                CommandBatchView.of(batch(false), List.of(target("SUCCEEDED"), target("QUEUED")))
                        .status());
        assertEquals(
                "RUNNING",
                CommandBatchView.of(batch(false), List.of(target("RUNNING"), target("FAILED")))
                        .status());
    }

    @Test
    void allSucceededIsSucceededAndNoneSucceededIsFailed() {
        assertEquals(
                "SUCCEEDED",
                CommandBatchView.of(batch(false), List.of(target("SUCCEEDED"), target("SUCCEEDED")))
                        .status());
        assertEquals(
                "FAILED",
                CommandBatchView.of(batch(false), List.of(target("FAILED"), target("TIMED_OUT")))
                        .status());
    }

    @Test
    void mixedTerminalIsPartial() {
        assertEquals(
                "PARTIAL",
                CommandBatchView.of(batch(false), List.of(target("SUCCEEDED"), target("FAILED")))
                        .status());
    }

    @Test
    void anAllTimedOutBatchIsFailedNotSucceeded() {
        // TIMED_OUT / ABORTED / LOST are terminal but not SUCCEEDED: counting successes, not failures, is what
        // keeps an all-timed-out batch from slipping through as SUCCEEDED.
        assertEquals(
                "FAILED",
                CommandBatchView.of(batch(false), List.of(target("TIMED_OUT"), target("ABORTED")))
                        .status());
    }

    @Test
    void cancelledBatchReadsCancelledOnlyWhenEveryTargetStopped() {
        assertEquals(
                "CANCELLED",
                CommandBatchView.of(batch(true), List.of(target("CANCELLED"), target("ABORTED")))
                        .status());
        assertEquals(
                "PARTIAL",
                CommandBatchView.of(batch(true), List.of(target("CANCELLED"), target("SUCCEEDED")))
                        .status());
    }

    @Test
    void targetStateDerivation() {
        CommandBatchTarget pending = CommandBatchTarget.pending(BATCH, AGENT, NOW);
        assertEquals("QUEUED", CommandBatchTargetView.of(pending, null, false).state());
        assertEquals("CANCELLED", CommandBatchTargetView.of(pending, null, true).state());

        UUID runId = UUID.randomUUID();
        CommandBatchTarget linked = new CommandBatchTarget(BATCH, AGENT, runId, null, NOW);
        assertEquals("LOST", CommandBatchTargetView.of(linked, null, false).state());

        CommandBatchTarget refused = new CommandBatchTarget(BATCH, AGENT, null, "no agent", NOW);
        assertEquals("FAILED", CommandBatchTargetView.of(refused, null, false).state());
        assertEquals("no agent", CommandBatchTargetView.of(refused, null, false).error());
    }

    @Test
    void variablesValidationRejectsBadNamesAndOversizeAndDuplicateKeys() {
        CommandBatchVariables.validate(Map.of("GOOD", "x"), Map.of());
        assertThrows(
                IllegalArgumentException.class, () -> CommandBatchVariables.validate(Map.of("bad-name", "x"), null));
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandBatchVariables.validate(Map.of("K", "x".repeat(2049)), null));
        assertThrows(IllegalArgumentException.class, () -> CommandBatchVariables.validate(Map.of("K", "a\0b"), null));
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandBatchVariables.validate(
                        Map.of("K", "x"), Map.of("K", UUID.randomUUID().toString())));
        assertThrows(
                IllegalArgumentException.class, () -> CommandBatchVariables.validate(null, Map.of("K", "not-a-uuid")));
    }

    @Test
    void batchInvariantsRefuseOutOfRangeLimits() {
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandBatch.unleased(
                        BATCH,
                        TenantId.STANDALONE,
                        UUID.randomUUID(),
                        "actor",
                        0,
                        2,
                        60_000L,
                        NOW,
                        Map.of(),
                        Map.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandBatch.unleased(
                        BATCH,
                        TenantId.STANDALONE,
                        UUID.randomUUID(),
                        "actor",
                        201,
                        2,
                        60_000L,
                        NOW,
                        Map.of(),
                        Map.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> CommandBatch.unleased(
                        BATCH,
                        TenantId.STANDALONE,
                        UUID.randomUUID(),
                        "actor",
                        1,
                        11,
                        60_000L,
                        NOW,
                        Map.of(),
                        Map.of()));
    }

    @Test
    void errorBoundingIsOnePlace() {
        assertEquals("dispatch refused", CommandBatchTarget.boundedError(null));
        assertEquals(256, CommandBatchTarget.boundedError("x".repeat(400)).length());
        assertThrows(
                IllegalArgumentException.class, () -> new CommandBatchTarget(BATCH, AGENT, null, "x".repeat(257), NOW));
    }
}
