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
package com.lightningpom.core.port;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Digests;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.protocol.FileDirection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What the control plane currently knows about file transfers: which ones are in flight, and how they ended.
 *
 * <p>Two implementations because the two deliveries genuinely differ. A standalone box can hold this in
 * memory — there is one instance, and a restart forgets nothing the audit chain does not already record. A
 * cluster has several instances and only one of them holds the socket, so the shared adapter exists to let an
 * operator <em>see</em> a transfer another instance is driving, and to let a cancel instruction reach that
 * instance. It still does not make the transfer resumable from here: the bytes are on whoever holds the
 * session, and pretending otherwise is the failure mode this project refuses to build.
 *
 * <p>What is stored is a digest of the path, never the path. The readable route lives in the audit detail,
 * where an operator is entitled to find it; this table is operational state, and copying customer file names
 * into a second, unhashed place is how a system grows a shadow inventory nobody designed.
 */
public interface TransferLedger {

    /**
     * Both text columns of {@code file_transfer} - {@code detail} and {@code cancel_requested} - are
     * VARCHAR(512) where a width is declared. SQLite declares bare {@code TEXT} and enforces no widths;
     * MySQL runs {@code STRICT_TRANS_TABLES}, so an over-long value is an error rather than a truncation.
     * Anyone handing a string to this port hands it to the narrower of two engines, and the operator's cancel
     * reason and a customer machine's refusal text are both free-form.
     */
    public static final int MAX_ROW_TEXT_CHARS = 512;

    /**
     * How a transfer ended, or that it has not.
     */
    enum State {
        IN_FLIGHT,
        COMPLETED,
        FAILED,
        CANCELLED
    }

    /**
     * Clipped to what a row can hold, at the storage boundary so the cluster delivery cannot fail where the
     * standalone one succeeds: the row carries the first {@link #MAX_ROW_TEXT_CHARS} characters and the chain
     * keeps the rest, because the row is operational state, not the record.
     */
    static String clipToRow(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= MAX_ROW_TEXT_CHARS ? text : text.substring(0, MAX_ROW_TEXT_CHARS);
    }

    /**
     * Registers a transfer as it begins. Called with the same numbers the peer was told, so a row can be read
     * next to the wire frames without anybody having to trust a second calculation.
     *
     * <p>Re-opening a known id <em>updates</em> it: that is a resume, and two rows for one transfer would make
     * "how many are in flight" a lie.
     */
    void opened(Transfer transfer);

    /**
     * Closes a transfer.
     *
     * <p>{@code verified} is the half a pull can only fill in at the end: the bytes are on somebody else's
     * machine when the row opens, so its size and digest are not knowable then. Without it a closed pull row
     * would read {@code size_bytes = 0} and an empty digest next to a {@code bytes_transferred} that says
     * otherwise — two numbers in one row disagreeing about the same file.
     *
     * @param verified what the receiver actually held, or {@code null} when nothing new was learned: a
     *                 refusal has nothing to report, and nothing else may overwrite the numbers the row
     *                 began with
     * @return false when nothing is registered under that id for that tenant, or when the row has already
     *         ended. The second half is what lets a reconciler race a driver: the driver's close wins, the
     *         reconciler's late close changes nothing, and no second terminal event is recorded
     */
    boolean finished(
            TenantId tenant,
            String transferId,
            State state,
            long bytesTransferred,
            Verified verified,
            String detail,
            Instant at);

    Optional<Transfer> find(TenantId tenant, String transferId);

    /**
     * The row for an id, without being told whose tenant it is.
     *
     * <p>For the one caller that holds an id and nothing else: the spool reconciler, whose published
     * downloads carry no tenant. The row is the only place that answers it, so the write lands in the chain
     * the transfer belongs to instead of nobody's. Not reachable from an operator route; the tenant-scoped
     * {@link #find} remains the read every request uses.
     */
    Optional<Transfer> findById(String transferId);

    /**
     * Leaves "somebody entitled has asked this to stop" on the row, without touching anybody's machine.
     *
     * <p>This exists for the one thing a shared table can do that a socket cannot: carry an instruction to the
     * instance actually driving the transfer. Only one control plane holds the agent's session, so the
     * instance answering the operator's {@code DELETE} may be the wrong one to send any frame at all. Writing
     * the intent here is the honest half of that request — durable, visible to the driver, and it does not
     * pretend the receiving instance notified anyone.
     *
     * <p>Returns false when the tenant has no {@code IN_FLIGHT} row under that id, the shape of both "already
     * ended" and "not yours": neither may be answered by writing on someone else's transfer.
     *
     * @param at when the instruction was given; the row's own age moves with it, so a driver polling this
     *           cannot race a collector into dropping the row as stale
     */
    boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at);

    /**
     * The reason left on the row by {@link #requestCancel}, or empty when nobody has asked.
     *
     * <p>Whoever is driving the transfer is the only reader that matters: it is the one party that can both
     * tell the peer to stop and wake the thread that is parked on the reply queue.
     */
    Optional<String> cancelRequested(TenantId tenant, String transferId);

    /**
     * The newest rows for one agent, newest first, capped at {@code limit}. Bounded on purpose: this feeds a
     * list endpoint, and "everything we ever knew about this machine" is not a page.
     */
    List<Transfer> recent(TenantId tenant, AgentId agent, int limit);

    /** The fallback window for adapters without a database; the JDBC adapter never reads this many. */
    int PAGE_FALLBACK_LIMIT = 1000;

    /**
     * One page of a machine's transfers for a caller's row scope. TRANSFER has no owner column, so
     * SELF contributes nothing and CUSTOM ids name transfer ids. The default slices {@link #recent} and
     * applies {@link #visible}; the JDBC adapter counts and pages in the database.
     */
    default PageResult<Transfer> pageRecent(
            TenantId tenant, AgentId agent, ResolvedScope scope, String callerId, PageRequest request) {
        List<Transfer> visible = recent(tenant, agent, PAGE_FALLBACK_LIMIT).stream()
                .filter(transfer -> visible(scope, transfer.transferId()))
                .toList();
        int from = (int) Math.min(request.offset(), visible.size());
        int to = Math.min(from + request.size(), visible.size());
        return PageResult.of(visible.subList(from, to), visible.size(), request);
    }

    /** Transfer ids are opaque strings, so only the CUSTOM form can name one; an unparseable id is not visible. */
    static boolean visible(ResolvedScope scope, String transferId) {
        if (scope.tenantWide()) {
            return true;
        }
        if (scope.ids().isEmpty()) {
            return false;
        }
        try {
            return scope.ids().contains(UUID.fromString(transferId));
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    /**
     * The newest rows for every named agent, each agent's window capped on its own, with the cancel
     * instruction each row carries — the whole fleet read in one round trip.
     *
     * <p>It exists for the page that answers "how many transfers are moving, how many were asked to stop, how
     * many stopped moving" for every machine at once. Per-machine reads turn that page into A + T queries,
     * and one flat list capped at the caller's limit would let a busy machine push every other machine's rows
     * out. The cap belongs where the claim needs it, per agent, so {@code rows().size() == perAgentLimit} on
     * one window separates "that is all there is" from "that is all this read went looking for".
     *
     * <p>The cancel instruction travels with the row because the row and the instruction are read at one
     * moment, not two statements that can disagree; only an {@code IN_FLIGHT} row can carry one. The default
     * implementation walks {@link #recent} and {@link #cancelRequested} so a test double stays correct; the
     * JDBC adapter overrides it with one statement, which is why the method is on the port at all.
     *
     * @param agents the machines to read, in the order the answer should carry them
     * @param perAgentLimit the most rows one agent's window may hold; positive
     */
    default List<AgentWindow> recentForAgents(TenantId tenant, List<AgentId> agents, int perAgentLimit) {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(agents, "agents");
        if (perAgentLimit < 1) {
            throw new IllegalArgumentException("perAgentLimit must be positive, got " + perAgentLimit);
        }
        List<AgentWindow> windows = new ArrayList<>(agents.size());
        for (AgentId agent : agents) {
            List<RecentTransfer> rows = new ArrayList<>();
            for (Transfer transfer : recent(tenant, agent, perAgentLimit)) {
                rows.add(new RecentTransfer(
                        transfer, cancelRequested(tenant, transfer.transferId()).isPresent()));
            }
            windows.add(new AgentWindow(agent, rows));
        }
        return List.copyOf(windows);
    }

    /**
     * Reports how far the bytes have actually got, and that they moved just now.
     *
     * <p>Only the thread driving the transfer calls this. The row carries two timestamps because they answer
     * two questions: {@code updatedAt} is when anybody last touched the row — including an operator filing a
     * cancel, which keeps the collector from sweeping the row out from under the driver that still has to
     * write its terminal — while {@code progressAt} is when bytes last arrived at the peer.
     *
     * <p>"Only a transfer still running can report progress" lives in the write's own condition rather than
     * in a read that precedes it: a terminal row, or one owned by another tenant, is answered by zero rows
     * updated, so a late report is impossible rather than merely unlikely.
     *
     * @return false when no in-flight row of that tenant carries that id
     */
    boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at);

    /**
     * Drops rows last touched before {@code now - keep}.
     *
     * <p>One knob for every state, including {@code IN_FLIGHT}. A driver that died without writing a
     * terminal would otherwise leave a row claiming a transfer is running forever, and the only honest
     * statement about a row that old is that it is no evidence.
     *
     * @return how many rows were dropped
     */
    int collect(Instant now, Duration keep);

    /**
     * The numbers a receiver can only state once it has held the bytes: the size it measured and the digest it
     * verified. Kept as one pair rather than two loose parameters because they are one claim — "this is the file
     * that arrived" — and writing half of it would put a size and a digest out of step with each other.
     */
    record Verified(long sizeBytes, String sha256) {

        public Verified {
            Objects.requireNonNull(sha256, "sha256");
            if (sizeBytes < 0) {
                throw new IllegalArgumentException("a verified size cannot be negative, got " + sizeBytes);
            }
        }
    }

    /**
     * One transfer as this ledger knows it.
     *
     * <p>Two timestamps, not one: {@code updatedAt} is the last time anybody touched the row (which is what
     * the collector ages on, so an operator's cancel genuinely keeps a row alive), and {@code progressAt} is
     * the last time the driver said bytes arrived. "Has this transfer stopped moving?" is the second one, and
     * only the second one — see {@link #progress}.
     */
    record Transfer(
            String transferId,
            TenantId tenant,
            AgentId agent,
            FileDirection direction,
            String pathDigest,
            long sizeBytes,
            String sha256,
            State state,
            long bytesTransferred,
            String detail,
            Instant openedAt,
            Instant updatedAt,
            Instant progressAt) {

        public Transfer {
            Objects.requireNonNull(transferId, "transferId");
            Objects.requireNonNull(tenant, "tenant");
            Objects.requireNonNull(agent, "agent");
            Objects.requireNonNull(direction, "direction");
            Objects.requireNonNull(pathDigest, "pathDigest");
            Objects.requireNonNull(sha256, "sha256");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(openedAt, "openedAt");
            Objects.requireNonNull(updatedAt, "updatedAt");
            Objects.requireNonNull(progressAt, "progressAt");
            detail = detail == null ? "" : detail;
        }

        /**
         * The row as it should be written when the transfer begins: nothing transferred yet, and the two
         * states that mean "not finished" kept out of reach of whoever constructs a request.
         */
        public static Transfer beginning(
                String transferId,
                TenantId tenant,
                AgentId agent,
                FileDirection direction,
                String rootId,
                String relativePath,
                long sizeBytes,
                String sha256,
                Instant at) {
            // Qualified, not bare: inside this record `pathDigest` names the component accessor, and the
            // compiler is right to refuse to guess which one a caller meant.
            return new Transfer(
                    transferId,
                    tenant,
                    agent,
                    direction,
                    TransferLedger.pathDigest(rootId, relativePath),
                    sizeBytes,
                    sha256,
                    State.IN_FLIGHT,
                    0L,
                    "",
                    at,
                    at,
                    at);
        }
    }

    /**
     * One agent's window from {@link #recentForAgents}: the machine, and its newest rows, newest first.
     *
     * <p>Rows are wrapped in {@link RecentTransfer} rather than returned bare because a fleet read needs one
     * per-row fact the transfer itself does not carry, and asking for it separately is the N+1 this method
     * exists to remove.
     */
    record AgentWindow(AgentId agent, List<RecentTransfer> rows) {

        public AgentWindow {
            Objects.requireNonNull(agent, "agent");
            rows = List.copyOf(rows);
        }
    }

    /**
     * One row of a fleet window plus the instruction that decides whether it should stop.
     *
     * <p>{@code cancelRequested} is the fact {@link #cancelRequested} answers, read from the same row instead
     * of from a second statement. An instruction can only sit on a transfer that is still in flight, so the
     * constructor refuses the pair the ledger itself would never produce.
     */
    record RecentTransfer(Transfer transfer, boolean cancelRequested) {

        public RecentTransfer {
            Objects.requireNonNull(transfer, "transfer");
            if (cancelRequested && transfer.state() != State.IN_FLIGHT) {
                throw new IllegalArgumentException(
                        "only an in-flight transfer can be asked to stop, got " + transfer.state());
            }
        }
    }

    /**
     * The digest of "which file, under which root". Exposed rather than left to callers because two
     * spellings of it would put different digests on the same path, and that is how a lookup quietly stops
     * finding anything.
     */
    static String pathDigest(String rootId, String relativePath) {
        return Digests.sha256Hex(rootId + " " + relativePath);
    }
}
