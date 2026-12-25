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
package com.lightningpom.core.build;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The batch's invariants: the counts must account for every target, and only a failed batch carries a reason.
 *
 * <p>These are the rules that let the console read "success X / failure Y" without querying the target rows, so
 * a row that breaks them is a row that lies about the machines.
 */
class BuildReleaseBatchTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-15T09:00:00Z");
    private static final UUID CONFIG = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();

    @Test
    void aRunningBatchHasDeliveredNothing() {
        BuildReleaseBatch running = batch(BuildReleaseBatchStatus.RUNNING, 2, 0, 0, null, null);
        assertEquals(BuildReleaseBatchStatus.RUNNING, running.status());
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.RUNNING, 2, 1, 0, null, null),
                "a running batch cannot have ended a target");
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildReleaseBatch(
                        UUID.randomUUID(),
                        TENANT,
                        CONFIG,
                        RUN,
                        BuildReleaseBatchStatus.RUNNING,
                        2,
                        0,
                        0,
                        null,
                        null,
                        "operator-1",
                        AT,
                        AT,
                        0,
                        0,
                        null,
                        null),
                "a running batch has no finishing time");
    }

    @Test
    void aSucceededBatchHasEveryTargetSucceeded() {
        assertDoesNotThrow(() -> batch(BuildReleaseBatchStatus.SUCCEEDED, 2, 2, 0, null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.SUCCEEDED, 2, 1, 1, null, null),
                "success is all of them");
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.SUCCEEDED, 2, 2, 0, "TARGETS_FAILED", null),
                "a succeeded batch carries no failure");
    }

    @Test
    void aPartialBatchHasBothASuccessAndAFailureAndNoSingleReason() {
        assertDoesNotThrow(() -> batch(BuildReleaseBatchStatus.PARTIAL, 2, 1, 1, null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.PARTIAL, 2, 2, 0, null, null),
                "all targets succeeded is not partial");
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.PARTIAL, 2, 0, 2, null, null),
                "no target succeeded is failed, not partial");
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.PARTIAL, 2, 1, 1, "TARGETS_FAILED", null),
                "a partial batch has no single reason");
    }

    @Test
    void aFailedBatchHasEveryTargetFailedAndNamesItsReason() {
        assertDoesNotThrow(
                () -> batch(BuildReleaseBatchStatus.FAILED, 2, 0, 2, BuildReleaseBatch.TARGETS_FAILED, "2 of 2"));
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.FAILED, 2, 0, 2, null, null),
                "a failed batch names its reason");
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.FAILED, 2, 1, 1, BuildReleaseBatch.TARGETS_FAILED, null),
                "a failed batch has no successes");
    }

    @Test
    void aTerminalBatchAccountsForEveryTarget() {
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.SUCCEEDED, 3, 2, 0, null, null),
                "a succeeded batch cannot leave a cancelled target unaccounted for");
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.FAILED, 3, 0, 2, "TARGETS_FAILED", null),
                "a failed batch cannot leave a cancelled target unaccounted for");
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.PARTIAL, 1, 2, 0, null, null),
                "succeeded + failed may not exceed targetCount");
    }

    @Test
    void aCancelledBatchHasNoSuccessAndAtLeastOneStoppedTarget() {
        // 3 targets, 0 succeeded, 1 failed, 2 cancelled: the gap is the cancelled ones, not a fake failure.
        assertDoesNotThrow(() -> batch(BuildReleaseBatchStatus.CANCELLED, 3, 0, 1, null, null));
        assertDoesNotThrow(() -> batch(BuildReleaseBatchStatus.CANCELLED, 3, 0, 0, null, null));
        // A partial records that some machines really hold the artifacts; the stopped ones are the gap.
        assertDoesNotThrow(() -> batch(BuildReleaseBatchStatus.PARTIAL, 3, 1, 1, null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.CANCELLED, 3, 1, 0, null, null),
                "a batch with a success is a PARTIAL, not a CANCELLED");
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.CANCELLED, 3, 0, 3, null, null),
                "a batch with no stopped target is a FAILED, not a CANCELLED");
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.CANCELLED, 3, 0, 1, "TARGETS_FAILED", null),
                "a cancelled batch has no failure of its own");
    }

    @Test
    void theWidthsAndBoundsAreTheColumns() {
        assertThrows(IllegalArgumentException.class, () -> batch(BuildReleaseBatchStatus.RUNNING, 0, 0, 0, null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(BuildReleaseBatchStatus.RUNNING, BuildReleaseBatch.MAX_TARGETS + 1, 0, 0, null, null));
        assertThrows(
                IllegalArgumentException.class, () -> batch(BuildReleaseBatchStatus.RUNNING, 1, -1, 0, null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildReleaseBatch(
                        UUID.randomUUID(),
                        TENANT,
                        CONFIG,
                        RUN,
                        BuildReleaseBatchStatus.FAILED,
                        1,
                        0,
                        1,
                        null,
                        null,
                        "operator-1",
                        AT,
                        AT,
                        -1,
                        0,
                        "TARGETS_FAILED",
                        null),
                "a negative delivery is not a count");
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(
                        BuildReleaseBatchStatus.FAILED,
                        1,
                        0,
                        1,
                        "x".repeat(BuildReleaseBatch.MAX_REASON_CHARS + 1),
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> batch(
                        BuildReleaseBatchStatus.FAILED,
                        1,
                        0,
                        1,
                        BuildReleaseBatch.TARGETS_FAILED,
                        "x".repeat(BuildReleaseBatch.MAX_DETAIL_CHARS + 1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildReleaseBatch(
                        UUID.randomUUID(),
                        TENANT,
                        CONFIG,
                        RUN,
                        BuildReleaseBatchStatus.RUNNING,
                        1,
                        0,
                        0,
                        null,
                        null,
                        "x".repeat(BuildReleaseBatch.MAX_REQUESTED_BY_CHARS + 1),
                        AT,
                        null,
                        0,
                        0,
                        null,
                        null));
    }

    private static BuildReleaseBatch batch(
            BuildReleaseBatchStatus status, int targetCount, int succeeded, int failed, String reason, String detail) {
        return new BuildReleaseBatch(
                UUID.randomUUID(),
                TENANT,
                CONFIG,
                RUN,
                status,
                targetCount,
                succeeded,
                failed,
                null,
                null,
                "operator-1",
                AT,
                status.isTerminal() ? AT.plusSeconds(5) : null,
                0,
                0,
                reason,
                detail);
    }
}
