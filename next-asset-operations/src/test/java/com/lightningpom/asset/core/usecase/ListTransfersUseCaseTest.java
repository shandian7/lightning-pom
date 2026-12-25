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
package com.lightningpom.asset.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.OpaqueBytes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The read side of the ledger, on the in-memory adapter: same rules as the write side about who may see
 * what, and the same reason the port has a second implementation.
 */
class ListTransfersUseCaseTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-11-02T09:00:00Z");
    private static final OpaqueBytes SHA = OpaqueBytes.fromHex("c".repeat(64));

    private final RecordingLedger ledger = new RecordingLedger();
    private final ListTransfersUseCase useCase = new ListTransfersUseCase(ledger);
    private final TenantId tenant = TenantId.STANDALONE;
    private final AgentId agent = AgentId.random();

    @Test
    void everyRoleThatReadsTheFleetAlsoReadsItsTransfers() {
        ledger.rows.add(new TransferLedger.Transfer(
                UUID.randomUUID().toString(),
                tenant,
                agent,
                FileDirection.PUSH,
                TransferLedger.pathDigest("apps", "deploy/app.jar"),
                4_096,
                SHA.toHex(),
                TransferLedger.State.COMPLETED,
                4_096,
                "outcome=ok",
                BASE_INSTANT,
                BASE_INSTANT,
                BASE_INSTANT));

        for (Role role : Role.values()) {
            List<TransferLedger.Transfer> rows = useCase.list(principal(role), tenant, agent, 10);
            assertEquals(1, rows.size(), role.name());
        }
    }

    /**
     * A caller from another tenant gets an empty answer, not somebody else's rows: the ledger is keyed by
     * id, so scoping has to happen on the way out rather than being trusted to the lookup.
     */
    @Test
    void anotherTenantsRowsAreNotReturned() {
        TenantId elsewhere = new TenantId(UUID.randomUUID());
        ledger.rows.add(new TransferLedger.Transfer(
                UUID.randomUUID().toString(),
                elsewhere,
                agent,
                FileDirection.PUSH,
                "digest",
                1,
                SHA.toHex(),
                TransferLedger.State.IN_FLIGHT,
                0,
                "",
                BASE_INSTANT,
                BASE_INSTANT,
                BASE_INSTANT));

        assertTrue(useCase.list(principal(Role.OWNER), tenant, agent, 10).isEmpty());
    }

    @Test
    void aCrossTenantCallerIsDeniedBeforeTheLedgerIsRead() {
        Principal foreign = new Principal("intruder", new TenantId(UUID.randomUUID()), Set.of(Role.OWNER));

        assertThrows(AuthorizationException.class, () -> useCase.list(foreign, tenant, agent, 10));
    }

    @Test
    void aLimitNobodyAskedForIsRefusedRatherThanGuessed() {
        Principal owner = principal(Role.OWNER);

        for (int bad : new int[] {0, -1}) {
            IllegalArgumentException refused =
                    assertThrows(IllegalArgumentException.class, () -> useCase.list(owner, tenant, agent, bad));
            assertEquals(
                    "limit must be between 1 and " + ListTransfersUseCase.MAX_PAGE + ", got " + bad,
                    refused.getMessage());
        }
        assertEquals(0, ledger.lastLimit, "a refused page must not reach the ledger");
    }

    @Test
    void thePageCeilingIsRefusedAndTheCeilingItselfIsAUsablePage() {
        Principal owner = principal(Role.OWNER);

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> useCase.list(owner, tenant, agent, ListTransfersUseCase.MAX_PAGE + 1));
        assertEquals(
                "limit must be between 1 and " + ListTransfersUseCase.MAX_PAGE + ", got "
                        + (ListTransfersUseCase.MAX_PAGE + 1),
                refused.getMessage());
        assertEquals(0, ledger.lastLimit, "an over-wide page must not reach the ledger either");

        assertTrue(useCase.list(owner, tenant, agent, ListTransfersUseCase.MAX_PAGE)
                .isEmpty());
        assertEquals(
                ListTransfersUseCase.MAX_PAGE,
                ledger.lastLimit,
                "the ceiling is a page size, not a clamp: it reaches the store as asked");
    }

    @Test
    void thePathDigestIsNotThePath() {
        String digest = TransferLedger.pathDigest("apps", "deploy/app.jar");

        ledger.rows.add(new TransferLedger.Transfer(
                UUID.randomUUID().toString(),
                tenant,
                agent,
                FileDirection.PULL,
                digest,
                0,
                "",
                TransferLedger.State.FAILED,
                0,
                "outcome=failed",
                BASE_INSTANT,
                BASE_INSTANT,
                BASE_INSTANT));

        String reported = useCase.list(principal(Role.OBSERVER), tenant, agent, 10)
                .getFirst()
                .pathDigest();
        assertTrue(reported.matches("[0-9a-f]{64}"), reported);
        assertTrue(!reported.contains("app.jar"), reported);
    }

    private Principal principal(Role role) {
        return new Principal("u-" + role, tenant, Set.of(role));
    }

    private static final class RecordingLedger implements TransferLedger {

        final List<Transfer> rows = new ArrayList<>();
        int lastLimit;

        @Override
        public void opened(Transfer transfer) {
            rows.add(transfer);
        }

        @Override
        public boolean finished(
                TenantId tenant,
                String transferId,
                State state,
                long bytesTransferred,
                Verified verified,
                String detail,
                Instant at) {
            rows.replaceAll(row -> row.transferId().equals(transferId)
                    ? new Transfer(
                            row.transferId(),
                            row.tenant(),
                            row.agent(),
                            row.direction(),
                            row.pathDigest(),
                            verified == null ? row.sizeBytes() : verified.sizeBytes(),
                            verified == null ? row.sha256() : verified.sha256(),
                            state,
                            bytesTransferred,
                            detail,
                            row.openedAt(),
                            at,
                            row.progressAt())
                    : row);
            return true;
        }

        @Override
        public boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
            // The driver reports progress; no use case does. A fake that quietly accepted it would let a
            // future test believe it had moved bytes it never moved.
            throw new UnsupportedOperationException("progress is reported by the thread driving the transfer");
        }

        @Override
        public boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at) {
            return true;
        }

        @Override
        public Optional<String> cancelRequested(TenantId tenant, String transferId) {
            return Optional.empty();
        }

        @Override
        public Optional<Transfer> find(TenantId tenant, String transferId) {
            return rows.stream()
                    .filter(row ->
                            row.tenant().equals(tenant) && row.transferId().equals(transferId))
                    .findFirst();
        }

        @Override
        public Optional<Transfer> findById(String transferId) {
            return rows.stream()
                    .filter(row -> row.transferId().equals(transferId))
                    .findFirst();
        }

        @Override
        public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
            lastLimit = limit;
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.agent().equals(agent))
                    .limit(limit)
                    .toList();
        }

        @Override
        public int collect(Instant now, Duration keep) {
            return 0;
        }
    }
}
