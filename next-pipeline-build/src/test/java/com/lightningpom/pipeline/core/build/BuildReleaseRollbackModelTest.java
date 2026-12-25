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
package com.lightningpom.pipeline.core.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseFileRollbackState;
import com.lightningpom.core.build.BuildReleaseRollback;
import com.lightningpom.core.build.BuildReleaseRollbackStatus;
import com.lightningpom.core.port.FileDeleteGateway;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The two rows a file-level rollback keeps, and the small value object the delete frame carries.
 *
 * <p>These records are the schema's argument made in Java: a CREATED file carries no old content, a
 * REPLACED file carries all of it, and a rollback's counts have to add up to the targets it names. The
 * domain refuses a row that claims something else, so the database CHECK and the record cannot drift.
 */
class BuildReleaseRollbackModelTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-17T09:00:00Z");
    private static final UUID BATCH = UUID.randomUUID();
    private static final UUID TARGET = UUID.randomUUID();
    private static final String SHA = "a".repeat(64);

    @Test
    void aReplacedFileCarriesTheOldDigestSizeAndGround() {
        BuildReleaseFile file = new BuildReleaseFile(
                UUID.randomUUID(),
                TENANT,
                BATCH,
                TARGET,
                "apps/widget.jar",
                BuildReleaseFileAction.REPLACED,
                SHA,
                12L,
                BATCH + "/" + TARGET + "/apps/widget.jar",
                BuildReleaseFileRollbackState.PENDING,
                AT,
                null);
        assertTrue(file.restorable());
        assertEquals("apps/widget.jar", file.relativePath());
    }

    @Test
    void aZeroByteReplacedFileIsRefusedBecauseTheProtocolCannotCarryItBack() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildReleaseFile(
                        UUID.randomUUID(),
                        TENANT,
                        BATCH,
                        TARGET,
                        "apps/empty.txt",
                        BuildReleaseFileAction.REPLACED,
                        SHA,
                        0L,
                        BATCH + "/" + TARGET + "/apps/empty.txt",
                        BuildReleaseFileRollbackState.PENDING,
                        AT,
                        null),
                "FileOpen refuses a zero-byte transfer, so a row that claims one could never be restored");
    }

    @Test
    void aCreatedFileMustNotPretendItKeptSomething() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildReleaseFile(
                        UUID.randomUUID(),
                        TENANT,
                        BATCH,
                        TARGET,
                        "apps/new.jar",
                        BuildReleaseFileAction.CREATED,
                        SHA,
                        0L,
                        null,
                        BuildReleaseFileRollbackState.PENDING,
                        AT,
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildReleaseFile(
                        UUID.randomUUID(),
                        TENANT,
                        BATCH,
                        TARGET,
                        "apps/new.jar",
                        BuildReleaseFileAction.CREATED,
                        null,
                        0L,
                        "somewhere",
                        BuildReleaseFileRollbackState.PENDING,
                        AT,
                        null));
    }

    @Test
    void aReplacedFileMustCarryItsOldContent() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildReleaseFile(
                        UUID.randomUUID(),
                        TENANT,
                        BATCH,
                        TARGET,
                        "apps/widget.jar",
                        BuildReleaseFileAction.REPLACED,
                        null,
                        1L,
                        "somewhere",
                        BuildReleaseFileRollbackState.PENDING,
                        AT,
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildReleaseFile(
                        UUID.randomUUID(),
                        TENANT,
                        BATCH,
                        TARGET,
                        "apps/widget.jar",
                        BuildReleaseFileAction.REPLACED,
                        SHA,
                        1L,
                        null,
                        BuildReleaseFileRollbackState.PENDING,
                        AT,
                        null));
    }

    @Test
    void aCapturedPathCannotClimbOutOfItsRoot() {
        for (String bad : new String[] {"/abs", "../x", "a//b", "a/./b", ""}) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new BuildReleaseFile(
                            UUID.randomUUID(),
                            TENANT,
                            BATCH,
                            TARGET,
                            bad,
                            BuildReleaseFileAction.CREATED,
                            null,
                            0L,
                            null,
                            BuildReleaseFileRollbackState.PENDING,
                            AT,
                            null),
                    "path '" + bad + "' must be refused before it reaches the agent");
        }
    }

    @Test
    void aRolledBackFileCarriesTheTimeItWasRolledBackAndNothingBeforeIt() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildReleaseFile(
                        UUID.randomUUID(),
                        TENANT,
                        BATCH,
                        TARGET,
                        "apps/widget.jar",
                        BuildReleaseFileAction.CREATED,
                        null,
                        0L,
                        null,
                        BuildReleaseFileRollbackState.ROLLED_BACK,
                        AT,
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildReleaseFile(
                        UUID.randomUUID(),
                        TENANT,
                        BATCH,
                        TARGET,
                        "apps/widget.jar",
                        BuildReleaseFileAction.CREATED,
                        null,
                        0L,
                        null,
                        BuildReleaseFileRollbackState.ROLLED_BACK,
                        AT,
                        AT.minusSeconds(1)));
        BuildReleaseFile done = new BuildReleaseFile(
                UUID.randomUUID(),
                TENANT,
                BATCH,
                TARGET,
                "apps/widget.jar",
                BuildReleaseFileAction.CREATED,
                null,
                0L,
                null,
                BuildReleaseFileRollbackState.ROLLED_BACK,
                AT,
                AT.plusSeconds(1));
        assertTrue(done.rolledBackAt().isAfter(done.capturedAt()));
    }

    @Test
    void aRollbackThatFinishedAccountsForEveryTargetItNamed() {
        BuildReleaseRollback done = new BuildReleaseRollback(
                UUID.randomUUID(),
                TENANT,
                BATCH,
                BuildReleaseRollbackStatus.PARTIAL,
                2,
                1,
                1,
                "operator-1",
                AT,
                AT.plusSeconds(5),
                null,
                null);
        assertTrue(done.isTerminal());
        assertEquals(2, done.targetCount());

        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildReleaseRollback(
                        UUID.randomUUID(),
                        TENANT,
                        BATCH,
                        BuildReleaseRollbackStatus.SUCCEEDED,
                        2,
                        1,
                        0,
                        "operator-1",
                        AT,
                        AT.plusSeconds(5),
                        null,
                        null),
                "a succeeded rollback has no failed target and must account for both");
    }

    @Test
    void aRunningRollbackHasNoCountsYet() {
        BuildReleaseRollback running = new BuildReleaseRollback(
                UUID.randomUUID(),
                TENANT,
                BATCH,
                BuildReleaseRollbackStatus.RUNNING,
                1,
                0,
                0,
                "operator-1",
                AT,
                null,
                null,
                null);
        assertTrue(!running.isTerminal());
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildReleaseRollback(
                        UUID.randomUUID(),
                        TENANT,
                        BATCH,
                        BuildReleaseRollbackStatus.RUNNING,
                        1,
                        1,
                        0,
                        "operator-1",
                        AT,
                        null,
                        null,
                        null));
    }

    @Test
    void aDeleteNamesOneRootAndOneRelativePath() {
        FileDeleteGateway.FileDelete delete = new FileDeleteGateway.FileDelete("apps", "widget.jar");
        assertEquals("apps", delete.rootId());
        assertThrows(IllegalArgumentException.class, () -> new FileDeleteGateway.FileDelete(" ", "x"));
        assertThrows(IllegalArgumentException.class, () -> new FileDeleteGateway.FileDelete("apps", " "));
        assertThrows(
                IllegalArgumentException.class,
                () -> new FileDeleteGateway.FileDelete("apps", "a\0b"),
                "NUL in a path is refused before a frame is built");
    }
}
