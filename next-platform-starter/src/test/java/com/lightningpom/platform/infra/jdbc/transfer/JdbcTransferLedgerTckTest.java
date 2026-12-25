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
package com.lightningpom.platform.infra.jdbc.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.tck.TransferLedgerTck;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The clustered adapter, exercised through the same suite as the in-memory one, so the two deliveries cannot
 * drift apart on what {@code IN_FLIGHT} means or on when a row stops being evidence.
 */
class JdbcTransferLedgerTckTest extends TransferLedgerTck {

    @TempDir
    static Path dir;

    static SqliteFixture fixture;

    @BeforeAll
    static void migrate() {
        fixture = new SqliteFixture(dir.resolve("transfer-ledger.db"));
    }

    @AfterAll
    static void close() {
        fixture.close();
    }

    @Override
    protected TransferLedger freshLedger() {
        fixture.jdbc().update("DELETE FROM file_transfer");
        return new JdbcTransferLedger(fixture.jdbc());
    }

    /**
     * Two objects over one engine is what "two control planes" means at this layer: neither can see the
     * other's memory, and an instruction only reaches its driver if it travels through the row.
     *
     * <p>The suite above can prove that each adapter answers correctly; it cannot prove that a write by one
     * connection is readable by another, because the memory adapter's honest answer there is "no" — a
     * standalone box has one instance. This is the clustered adapter's own claim, so it lives here.
     */
    @Test
    void anInstructionWrittenByOneLedgerObjectIsReadByAnotherOverTheSameEngine() {
        TransferLedger asked = freshLedger();
        String id = open(asked, "apps", "deploy/sibling.jar", 4_096);
        TransferLedger driving = new JdbcTransferLedger(fixture.jdbc());

        assertTrue(asked.requestCancel(TENANT, id, "asked elsewhere", BASE.plusSeconds(1)));
        assertEquals(
                "asked elsewhere",
                driving.cancelRequested(TENANT, id).orElseThrow(),
                "the driver reads what the other instance wrote, without the two of them sharing anything");

        // The close is written by the driver and taken back by whoever asked: an instruction on a terminal
        // row would keep telling readers to stop something that already stopped.
        assertTrue(driving.finished(
                TENANT, id, TransferLedger.State.CANCELLED, 0, null, "cancelled", BASE.plusSeconds(2)));
        assertTrue(asked.cancelRequested(TENANT, id).isEmpty());
    }
}
