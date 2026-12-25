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
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Abort instructions that have to survive the instance that received them.
 *
 * <p>A cluster runs several control planes and exactly one of them holds an agent's session, so the instance
 * that answers an operator's abort may be the wrong one to send any frame. This is the same mechanism the
 * transfer ledger's cancel column uses ({@link TransferLedger#requestCancel}), with one difference that
 * matters: a transfer has a row whose ownership and state can be checked before an instruction is accepted,
 * and a command has none. So this store cannot answer "no such command" or "it already finished" — it holds
 * decisions. What it can now say is what became of one: a row carries its state, so a reader can tell a
 * decision still waiting from one the driver delivered and one that aged out. Before that, all three were the
 * same absence, and an operator who asked again got the same answer for a stop that landed and a stop that
 * quietly expired.
 *
 * <p>Deliberately not a command ledger. "What is running on that machine" is already answered per machine by
 * the heartbeat's running-command report; a second, fleet-wide copy of it would be a feature nobody asked
 * for, with its own terminal states and its own writer to keep honest.
 *
 * <p>The writer and the consumer are both in the delivery: an operator's abort that cannot reach the
 * holding session files an instruction, and the agent's next heartbeat reads it, sends the frame and then
 * marks the row delivered. They landed together so the HTTP answer never promises a stop that nobody
 * delivers; the consumer is driven by heartbeats, not by a polling timer.
 *
 * <p>Terminal rows are kept for the same window as pending ones and then collected, so the trace is readable
 * for a day without the table growing forever. Nothing here chooses a threshold: the window is the one the
 * delivery already agreed to, and a caller that wants a different retention is asking for a different knob.
 */
public interface CommandAbortStore {

    /**
     * The reason column's width, held at the storage boundary for the same reason {@link TransferLedger}
     * holds its own: MySQL runs {@code STRICT_TRANS_TABLES} and refuses an over-long value where SQLite
     * accepts it, and an operator's reason is free-form text.
     */
    int MAX_ROW_TEXT_CHARS = 512;

    /**
     * The width of {@code command_id}, and therefore the longest id an operator may ask to stop. A path
     * variable arrives unbounded, so the writer checks it here rather than discovering the engine's own
     * refusal: MySQL answers an over-long value with a truncation error, and 400 naming the limit is the
     * answer a caller can act on.
     */
    int MAX_COMMAND_ID_CHARS = 64;

    /**
     * How long an unclaimed instruction stays. It is generous on purpose: an instruction that ages out is an
     * operator's request silently dropped, and a row costs nothing, so the window has to be wider than any
     * command anybody actually runs. Pruning happens on the way in, not on a timer.
     */
    Duration INSTRUCTION_KEEP = Duration.ofDays(1);

    /**
     * What became of a filed decision. {@code PENDING} is waiting for the instance that holds the session,
     * {@code DELIVERED} means a driver sent the frame, {@code EXPIRED} means nobody did inside the window.
     * A command with no row at all is a fourth answer the read face gives, not a state a row can hold.
     */
    enum InstructionState {
        PENDING,
        DELIVERED,
        EXPIRED
    }

    static String clipToRow(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= MAX_ROW_TEXT_CHARS ? text : text.substring(0, MAX_ROW_TEXT_CHARS);
    }

    /**
     * Files "stop this command", or refreshes the reason and the time of an instruction this tenant already
     * filed. Newest wins: an operator who asks twice with a better reason meant the second one.
     *
     * @return false when that command id is already filed under another tenant. One id names one row for the
     *         whole deployment, so that is a collision rather than a second instruction, and answering it
     *         quietly would retarget somebody else's decision
     */
    boolean request(TenantId tenant, AgentId agent, String commandId, String reason, Instant at);

    /**
     * Files a stage-correlated abort with enough metadata for a durable ACK round trip.
     *
     * <p>This is a second method rather than a default: the correlation is what the acknowledgement is matched
     * on, so an implementation that quietly dropped it would leave the platform waiting for an answer it can
     * never match.
     */
    boolean request(
            TenantId tenant,
            AgentId agent,
            String commandId,
            String reason,
            Instant at,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired);

    /** The instruction left for that command, or empty when nobody has asked this tenant's question. */
    Optional<Instruction> find(TenantId tenant, String commandId);

    /**
     * Marks the instruction delivered once the driver has sent the frame. Returns whether there was a pending
     * one to consume, so a driver that finds nothing does not report that it delivered anything. The row stays
     * as evidence: deleting it here is what made a delivered stop indistinguishable from an expired one.
     */
    boolean markDelivered(TenantId tenant, String commandId, Instant at);

    /**
     * Ages out pending instructions filed before {@code now - keep}, and collects terminal rows whose state is
     * older than the same window. An instruction for a command that ended without anybody consuming it would
     * otherwise sit here claiming something is still being asked to stop; a terminal row kept forever would
     * grow the table without bound.
     *
     * @return how many pending instructions became expired on this pass, which is the number the operations
     *         page reports - not the number of rows deleted
     */
    int collect(Instant now, Duration keep);

    /**
     * One filed decision. The reason is clipped to what a row can hold; the chain keeps what it keeps.
     * {@code stateAt} is when the row entered its current state, which for a pending row is the filing time and
     * for a terminal one is the delivery or the expiry - the two questions a reader asks are different.
     */
    record Instruction(
            TenantId tenant,
            AgentId agent,
            String commandId,
            String reason,
            Instant requestedAt,
            InstructionState state,
            Instant stateAt,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired) {

        /** The legacy instruction shape: no stage correlation and no acknowledgement required. */
        public Instruction(
                TenantId tenant,
                AgentId agent,
                String commandId,
                String reason,
                Instant requestedAt,
                InstructionState state,
                Instant stateAt) {
            this(tenant, agent, commandId, reason, requestedAt, state, stateAt, null, null, 1, null, false);
        }

        public Instruction {
            Objects.requireNonNull(tenant, "tenant");
            Objects.requireNonNull(agent, "agent");
            Objects.requireNonNull(commandId, "commandId");
            Objects.requireNonNull(requestedAt, "requestedAt");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(stateAt, "stateAt");
            reason = reason == null ? "" : reason;
            if (attempt < 1) {
                throw new IllegalArgumentException("attempt must be at least 1");
            }
            if (ackRequired && (runId == null || stageRunId == null || ackToken == null)) {
                throw new IllegalArgumentException("an acknowledged abort carries runId, stageRunId and ackToken");
            }
        }
    }
}
