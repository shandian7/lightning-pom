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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.protocol.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * The standalone delivery's idea of what is transferring: a map, bounded, with a collector.
 *
 * <p>Memory is right here because there is one instance and the durable story is already elsewhere — every
 * transfer writes its beginning and its end into the audit chain, so a restart that empties this table loses
 * the ability to say "one is running right now" and nothing more. Spending a disk write per progress update
 * to keep even that would be the wrong trade, and the old project paid exactly that price for state nobody
 * read.
 *
 * <p>It is bounded because an unbounded map that grows with every file ever moved is how the old implementation ended up: a {@code HashMap} with no eviction, correct until the day the box
 * runs out.
 */
public final class InMemoryTransferLedger implements TransferLedger {

    /**
     * Enough for one machine's worth of concurrent transfers and the operator's glance back, small enough
     * that nobody has to think about it. Oldest finished rows go first when it overflows.
     */
    static final int MAX_ROWS = 1_000;

    private final Map<String, Transfer> rows = new ConcurrentHashMap<>();

    /**
     * Cancel instructions left for whoever is driving the transfer. A second map rather than a column on the
     * row because the memory adapter has exactly one driver — itself — and this exists for the delivery where
     * the reader and the writer are different processes.
     */
    private final Map<String, String> cancelRequests = new ConcurrentHashMap<>();

    @Override
    public void opened(Transfer transfer) {
        // One id names one row across the whole deployment, because that is what the table's primary key
        // says. A second tenant turning up with the same id is a collision rather than a resume, and
        // replacing the row would quietly retire another tenant's transfer record - the memory adapter used
        // to do exactly that, while the database one rewrote the row and kept the original owner.
        // The tenant check and the write are one step: two tenants racing to open the same id must not
        // both read "nobody holds it" and then overwrite each other. Throwing from the mapping function
        // leaves the map unchanged, which is exactly the refusal.
        rows.compute(transfer.transferId(), (_, held) -> {
            if (held != null && !held.tenant().equals(transfer.tenant())) {
                throw new FileTransferRejectedException(
                        ErrorCode.CONFLICT, "transfer " + transfer.transferId() + " already belongs to another tenant");
            }
            return transfer;
        });
        if (rows.size() > MAX_ROWS) {
            evictOldestFinished(rows.size() - MAX_ROWS);
        }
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
        // Check and write in one atomic step: this is the close a driver and a reconciler race on, and
        // "read IN_FLIGHT, then put" lets both win. The same condition the JDBC adapter carries in its
        // WHERE lives here in the mapping function, so the two deliveries answer the race alike.
        AtomicBoolean closed = new AtomicBoolean();
        rows.compute(transferId, (_, row) -> {
            boolean writable = row != null && row.tenant().equals(tenant) && row.state() == State.IN_FLIGHT;
            closed.set(writable);
            if (!writable) {
                return row;
            }
            return new Transfer(
                    row.transferId(),
                    row.tenant(),
                    row.agent(),
                    row.direction(),
                    row.pathDigest(),
                    verified == null ? row.sizeBytes() : verified.sizeBytes(),
                    verified == null ? row.sha256() : verified.sha256(),
                    state,
                    bytesTransferred,
                    TransferLedger.clipToRow(detail),
                    // closing a row is not bytes moving, so the progress timestamp keeps saying when the last
                    // block actually arrived — which for a transfer that never reported any is when it opened.
                    row.openedAt(),
                    at,
                    row.progressAt());
        });
        // An instruction nobody acted on must not outlive the transfer it was about: the id is never reused,
        // so a leftover would be a slow leak rather than a wrong answer, and both are worth avoiding.
        if (closed.get() && state != State.IN_FLIGHT) {
            cancelRequests.remove(transferId);
        }
        return closed.get();
    }

    @Override
    public Optional<Transfer> find(TenantId tenant, String transferId) {
        Transfer row = rows.get(transferId);
        return row != null && row.tenant().equals(tenant) ? Optional.of(row) : Optional.empty();
    }

    @Override
    public Optional<Transfer> findById(String transferId) {
        return Optional.ofNullable(rows.get(transferId));
    }

    @Override
    public boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at) {
        String clipped = TransferLedger.clipToRow(reason);
        // The instruction is written first so a close that wins the race clears it; if the row turns out
        // to be terminal, this call takes its own instruction back (and only its own) instead of leaving
        // one behind on a record something already closed.
        cancelRequests.put(transferId, clipped);
        AtomicBoolean touched = new AtomicBoolean();
        rows.compute(transferId, (_, row) -> {
            boolean writable = row != null && row.tenant().equals(tenant) && row.state() == State.IN_FLIGHT;
            touched.set(writable);
            if (!writable) {
                return row;
            }
            // The touch is recorded — that is what keeps the collector from sweeping a row out from under the
            // driver that still owes it a terminal — but filing an instruction is not bytes moving, so the
            // progress timestamp is carried over untouched. On the two-JVM measurement of 2026-11-04 the
            // operator pressing cancel was what made an abandoned row look fresh.
            return new Transfer(
                    row.transferId(),
                    row.tenant(),
                    row.agent(),
                    row.direction(),
                    row.pathDigest(),
                    row.sizeBytes(),
                    row.sha256(),
                    row.state(),
                    row.bytesTransferred(),
                    row.detail(),
                    row.openedAt(),
                    at,
                    row.progressAt());
        });
        if (!touched.get()) {
            cancelRequests.remove(transferId, clipped);
            return false;
        }
        return true;
    }

    @Override
    public boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
        // Same condition the JDBC adapter puts in its WHERE, including the touch: a transfer that has been
        // moving bytes for three hours is not a stale row waiting to be collected. It is atomic here for
        // the reason the port's javadoc gives — "a late report is impossible rather than merely unlikely" —
        // so a report that races the terminal cannot put an IN_FLIGHT row back over it.
        AtomicBoolean updated = new AtomicBoolean();
        rows.compute(transferId, (_, row) -> {
            boolean writable = row != null && row.tenant().equals(tenant) && row.state() == State.IN_FLIGHT;
            updated.set(writable);
            if (!writable) {
                return row;
            }
            return new Transfer(
                    row.transferId(),
                    row.tenant(),
                    row.agent(),
                    row.direction(),
                    row.pathDigest(),
                    row.sizeBytes(),
                    row.sha256(),
                    row.state(),
                    bytesTransferred,
                    row.detail(),
                    row.openedAt(),
                    at,
                    at);
        });
        return updated.get();
    }

    @Override
    public Optional<String> cancelRequested(TenantId tenant, String transferId) {
        Transfer row = rows.get(transferId);
        if (row == null || !row.tenant().equals(tenant) || row.state() != State.IN_FLIGHT) {
            return Optional.empty();
        }
        return Optional.ofNullable(cancelRequests.get(transferId));
    }

    @Override
    public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
        List<Transfer> matches = rows.values().stream()
                .filter(row -> row.tenant().equals(tenant) && row.agent().equals(agent))
                .sorted(NEWEST_FIRST)
                .collect(Collectors.toCollection(ArrayList::new));
        return matches.size() <= limit ? matches : List.copyOf(matches.subList(0, limit));
    }

    /**
     * The fleet window over the same map the single-agent read walks. The instruction is folded in from the
     * side map instead of being asked per transfer, and the per-agent cap is applied before the window is
     * handed out: a caller that sees a full window has to be told the count is a floor, and that judgement
     * belongs to the caller rather than to a hidden second cap here.
     */
    @Override
    public List<AgentWindow> recentForAgents(TenantId tenant, List<AgentId> agents, int perAgentLimit) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(agents, "agents");
        if (perAgentLimit < 1) {
            throw new IllegalArgumentException("perAgentLimit must be positive, got " + perAgentLimit);
        }
        List<AgentWindow> windows = new ArrayList<>(agents.size());
        for (AgentId agent : agents) {
            List<RecentTransfer> window = new ArrayList<>();
            for (Transfer row : recent(tenant, agent, perAgentLimit)) {
                window.add(new RecentTransfer(
                        row, cancelRequested(tenant, row.transferId()).isPresent()));
            }
            windows.add(new AgentWindow(agent, window));
        }
        return List.copyOf(windows);
    }

    @Override
    public int collect(Instant now, Duration keep) {
        Instant cutoff = now.minus(keep);
        int dropped = 0;
        // The age is read from the row being removed, not from the snapshot the walk started with: a
        // progress report that lands mid-walk moves the row out of the window, and the removal has to see it.
        for (String transferId : rows.keySet()) {
            AtomicBoolean removed = new AtomicBoolean();
            rows.computeIfPresent(transferId, (_, row) -> {
                removed.set(row.updatedAt().isBefore(cutoff));
                return removed.get() ? null : row;
            });
            if (removed.get()) {
                cancelRequests.remove(transferId);
                dropped++;
            }
        }
        return dropped;
    }

    /**
     * Newest first, with the id breaking ties so the order is total: an answer that changes between two
     * identical writes is a list nobody can page through.
     */
    private static final Comparator<Transfer> NEWEST_FIRST = Comparator.comparing(Transfer::openedAt)
            .thenComparing(Transfer::transferId)
            .reversed();

    private void evictOldestFinished(int howMany) {
        List<Transfer> closable = rows.values().stream()
                .filter(row -> row.state() != State.IN_FLIGHT)
                .sorted(Comparator.comparing(Transfer::updatedAt))
                .collect(Collectors.toCollection(ArrayList::new));
        int evicted = 0;
        for (Transfer row : closable) {
            if (evicted >= howMany) {
                return;
            }
            AtomicBoolean removed = new AtomicBoolean();
            // A resume can turn the snapshot's finished row back into an in-flight one; losing that row
            // would lose the transfer, so the removal re-checks the state it is deleting.
            rows.computeIfPresent(row.transferId(), (_, current) -> {
                removed.set(current.state() != State.IN_FLIGHT);
                return removed.get() ? null : current;
            });
            if (removed.get()) {
                cancelRequests.remove(row.transferId());
                evicted++;
            }
        }
    }
}
