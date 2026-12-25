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
package com.lightningpom.platform.infra.jdbc.abort;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.tck.RunningCommandStoreTck;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The clustered mirror through the same suite as the in-memory one, plus the claim this table exists for:
 * a report written by one instance is readable by another over the same engine.
 */
class JdbcRunningCommandStoreTckTest extends RunningCommandStoreTck {

    @TempDir
    static Path dir;

    static SqliteFixture fixture;

    @BeforeAll
    static void migrate() {
        fixture = new SqliteFixture(dir.resolve("command-running.db"));
    }

    @AfterAll
    static void close() {
        fixture.close();
    }

    @Override
    protected RunningCommandStore freshStore() {
        fixture.jdbc().update("DELETE FROM command_running");
        return new JdbcRunningCommandStore(fixture.jdbc());
    }

    @Test
    void aReportWrittenByOneInstanceIsReadByAnotherOverTheSameEngine() {
        RunningCommandStore holding = freshStore();
        RunningCommandStore answering = new JdbcRunningCommandStore(fixture.jdbc());

        holding.report(TENANT, AGENT, List.of("c-from-somewhere-else"), BASE_INSTANT);

        assertEquals(
                List.of("c-from-somewhere-else"),
                answering.list(TENANT, AGENT, 10).stream()
                        .map(RunningCommandStore.Running::commandId)
                        .toList(),
                "the instance that answers the operator cannot see what the instance holding the socket said");
    }
}
