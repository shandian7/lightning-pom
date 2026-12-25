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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildOutcome;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.SvnBuildJob;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BuildRunRevisionTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-17T09:00:00Z");

    @Test
    void aSvnTerminalCarriesItsRevisionAndNoCommit() {
        BuildRun run = new BuildRun(
                UUID.randomUUID(),
                TENANT,
                UUID.randomUUID(),
                1,
                BuildRunStatus.SUCCEEDED,
                AgentId.random(),
                "owner-1",
                NOW,
                NOW,
                NOW,
                0,
                null,
                false,
                null,
                "42");

        assertEquals("42", run.sourceRevision());
        assertNull(run.commitSha());
        assertTrue(new BuildRun(
                        UUID.randomUUID(),
                        TENANT,
                        UUID.randomUUID(),
                        1,
                        BuildRunStatus.UP_TO_DATE,
                        AgentId.random(),
                        "owner-1",
                        NOW,
                        NOW,
                        NOW,
                        null,
                        null,
                        false,
                        null,
                        "42")
                .isTerminal());
    }

    @Test
    void anUpToDateRunNeedsACommitOrARevisionAndARecvisionIsDecimal() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildRun(
                        UUID.randomUUID(),
                        TENANT,
                        UUID.randomUUID(),
                        1,
                        BuildRunStatus.UP_TO_DATE,
                        AgentId.random(),
                        "owner-1",
                        NOW,
                        NOW,
                        NOW,
                        null,
                        null,
                        false,
                        null,
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildRun(
                        UUID.randomUUID(),
                        TENANT,
                        UUID.randomUUID(),
                        1,
                        BuildRunStatus.SUCCEEDED,
                        AgentId.random(),
                        "owner-1",
                        NOW,
                        NOW,
                        NOW,
                        0,
                        null,
                        false,
                        null,
                        "HEAD"));
    }

    @Test
    void anOutcomeAndAJobNameTheSameRevision() {
        assertEquals("42", BuildOutcome.upToDate(null, "42").sourceRevision());
        assertEquals("42", BuildOutcome.exited(0, null, "42").sourceRevision());
        assertThrows(IllegalArgumentException.class, () -> BuildOutcome.exited(0, null, "main"));
        assertThrows(IllegalArgumentException.class, () -> new BuildOutcome(null, null, null, true));
        assertEquals(
                "files",
                new SvnBuildJob(
                                UUID.randomUUID().toString(),
                                1,
                                "svn://host/repo",
                                null,
                                null,
                                null,
                                null,
                                "true",
                                60_000,
                                null,
                                List.of(),
                                0,
                                "files")
                        .depth());
    }
}
