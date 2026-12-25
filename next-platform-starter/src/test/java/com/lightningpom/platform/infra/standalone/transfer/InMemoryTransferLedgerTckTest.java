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
package com.lightningpom.platform.infra.standalone.transfer;

import static com.lightningpom.core.port.TransferLedger.State;
import static com.lightningpom.core.port.TransferLedger.Transfer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.platform.tck.TransferLedgerTck;
import com.lightningpom.protocol.FileDirection;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The standalone adapter against the same rules the clustered one has to pass, plus the one promise memory
 * makes that a database does not: it stays a fixed size.
 */
class InMemoryTransferLedgerTckTest extends TransferLedgerTck {

    @Override
    protected TransferLedger freshLedger() {
        return new InMemoryTransferLedger();
    }

    /**
     * The failure this exists to prevent is the old project's {@code HashMap} that only ever grew — correct
     * until the day the box runs out. Overflow gives up finished rows before in-flight ones, because dropping
     * a transfer that is actually moving is worse than dropping one that already ended and is recorded in the
     * chain anyway.
     */
    @Test
    void overflowingTheLedgerDropsFinishedRowsBeforeTheOnesStillMoving() {
        InMemoryTransferLedger ledger = new InMemoryTransferLedger();
        Instant at = BASE;
        String stillRunning = UUID.randomUUID().toString();
        ledger.opened(Transfer.beginning(
                stillRunning, TENANT, AGENT, FileDirection.PUSH, "apps", "deploy/running.jar", 1, SHA, at));

        for (int i = 0; i < InMemoryTransferLedger.MAX_ROWS + 50; i++) {
            String id = UUID.randomUUID().toString();
            ledger.opened(Transfer.beginning(
                    id,
                    TENANT,
                    AGENT,
                    FileDirection.PUSH,
                    "apps",
                    "deploy/" + i + ".jar",
                    1,
                    SHA,
                    at.plusSeconds(i + 1)));
            ledger.finished(TENANT, id, State.COMPLETED, 1, null, "done", at.plusSeconds(i + 1));
        }

        assertEquals(
                InMemoryTransferLedger.MAX_ROWS,
                ledger.recent(TENANT, AGENT, MAX_PAGES).size(),
                "the ledger holds its cap and no more");
        assertTrue(
                ledger.find(TENANT, stillRunning).isPresent(),
                "the row that is still moving is the last one overflow takes");
    }

    private static final int MAX_PAGES = 100_000;
}
