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
package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandRefusedException;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.protocol.CommandOutput;
import com.lightningpom.protocol.CommandRefused;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.TransferFrame;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The awaiting commands, the abort bookkeeping and the transfer reply queues of one agent connection, plus the
 * combined close that ends them and every family above.
 *
 * <p>Extracted from {@link AgentSession}: the session adds the transport and lifecycle on top of this support
 * hierarchy, and its public per-command methods are inherited unchanged. The activation guard is a hook because
 * only the session owns the {@code PENDING/ACTIVE/CLOSING/CLOSED} state.
 */
abstract class AgentSessionSupport extends AgentSessionTracks {

    /**
     * How many consecutive heartbeats must omit a command before its result is called lost. Two, because one
     * absence is produced by two ordinary races: a dispatch still on the wire when the agent took its
     * snapshot, and a result handed to the transport but not yet decoded here. A whole heartbeat interval
     * later neither is still in flight.
     */
    private static final int IDLE_REPORTS_BEFORE_LOST = 2;

    private final Map<String, PendingCommand> awaiting = new ConcurrentHashMap<>();
    private final Object commandLock = new Object();
    private final Set<String> abortsSent = ConcurrentHashMap.newKeySet();

    /**
     * The last running-command list this machine reported, or null when it has never beaten: the only answer
     * this instance can give about a command it is not awaiting, and an instruction for something the machine
     * says it is not running would be filed forever rather than ignored.
     */
    private volatile List<String> lastReportedRunning;

    /**
     * Replies for transfers in flight, one bounded queue each.
     *
     * <p>Acks are demanded by number rather than remembered as a future because they arrive faster than any
     * caller can await them; the queue is bounded, so a stuck sender is the one that blocks, not the heap.
     */
    private final Map<String, BlockingQueue<TransferFrame>> transfers = new ConcurrentHashMap<>();

    protected AgentSessionSupport(AgentRecord agent) {
        super(agent);
    }

    /** Throws the session's unreachable refusal unless the handshake has activated it. */
    abstract void refuseIfNotActive(String message);

    /** Whether this session is the one waiting for that command's answer - the only party that can abort it. */
    boolean isDriving(String commandId) {
        return awaiting.containsKey(commandId);
    }

    /**
     * Whether this session can say the machine is not running that command. False before the first heartbeat:
     * an empty answer and an unanswered question are not the same thing, and only the first entitles a refusal.
     */
    boolean knowsItIsNotRunning(String commandId) {
        List<String> reported = lastReportedRunning;
        return reported != null && !reported.contains(commandId);
    }

    CompletableFuture<CommandResult> stage(String commandId) {
        synchronized (commandLock) {
            refuseIfNotActive("agent " + agentName() + " session is not active");
            CompletableFuture<CommandResult> future = new CompletableFuture<>();
            PendingCommand previous = awaiting.putIfAbsent(commandId, new PendingCommand(future));
            if (previous != null) {
                throw new IllegalStateException("command " + commandId + " is already awaiting a result");
            }
            return future;
        }
    }

    void abandon(String commandId) {
        awaiting.remove(commandId);
    }

    /** Fails every command whose answer died with this transport. Safe to call more than once. */
    void abandonCommands() {
        synchronized (commandLock) {
            AgentUnreachableException gone =
                    new AgentUnreachableException("agent " + agentName() + " closed its session");
            for (PendingCommand pending : awaiting.values()) {
                pending.answer.completeExceptionally(gone);
            }
            awaiting.clear();
        }
    }

    /**
     * Reads one heartbeat as an answer about the commands this session is still waiting for, and gives up on
     * the ones the machine says it is no longer running. Returns the ids given up on, in the order the map
     * handed them over.
     *
     * <p>Absence alone is not evidence. The agent snapshots the set when it sends, so a dispatch still on the
     * wire is missing from a heartbeat that arrives after the command was staged; and the agent unregisters a
     * command only once its result has been handed to the transport, so an id that finished normally may be
     * absent for the moment before its result is decoded here. Both are one-heartbeat-wide, which is why the
     * verdict needs {@link #IDLE_REPORTS_BEFORE_LOST} consecutive absences and why a report naming the command
     * clears the count rather than merely skipping it.
     *
     * <p>The wait ends with {@link CommandResultLostException}, not with a made-up result: the exit status is
     * gone, and completing the future with a null exit code would say the command was killed.
     */
    public List<String> reconcile(List<String> running) {
        if (!reportsRunningCommands()) {
            return List.of();
        }
        lastReportedRunning = List.copyOf(running);
        abortsSent.retainAll(running);
        List<String> lost = new ArrayList<>();
        for (Map.Entry<String, PendingCommand> entry : awaiting.entrySet()) {
            PendingCommand pending = entry.getValue();
            if (running.contains(entry.getKey())) {
                pending.idleReports.set(0);
                continue;
            }
            if (pending.idleReports.incrementAndGet() < IDLE_REPORTS_BEFORE_LOST) {
                continue;
            }
            if (awaiting.remove(entry.getKey(), pending)) {
                pending.answer.completeExceptionally(new CommandResultLostException(
                        "agent " + agentName() + " reports it is no longer running command " + entry.getKey()
                                + ", and no result for it arrived; the outcome is lost"));
                lost.add(entry.getKey());
            }
        }
        return List.copyOf(lost);
    }

    /** Records that this session asked for the command to stop; consulted by the filed-abort path. */
    void markAborted(String commandId) {
        abortsSent.add(commandId);
    }

    /**
     * Whether this session already asked for that command to stop. The instance-local path does not consult it:
     * an operator pressing abort twice on the machine that holds the socket means it twice, and the agent's own
     * refusal is the answer.
     *
     * <p>The filed path does, because there nobody is pressing anything - a beat is.
     */
    boolean alreadyAborted(String commandId) {
        return abortsSent.contains(commandId);
    }

    void deliver(CommandOutput output) {
        PendingCommand pending = awaiting.get(output.commandId());
        if (pending != null) {
            pending.output(output);
        }
    }

    void deliver(CommandResult result) {
        PendingCommand pending = awaiting.remove(result.commandId());
        if (pending != null) {
            pending.answer.complete(pending.result(result));
        }
    }

    /**
     * Answers a waiting command with the machine's refusal.
     *
     * <p>The future is completed exceptionally rather than with a made-up result: the caller asked for a
     * command to run and the answer is that it did not run, and the exception is what carries that.
     */
    void deliverRefusal(CommandRefused refusal) {
        PendingCommand pending = awaiting.remove(refusal.commandId());
        if (pending != null) {
            pending.answer.completeExceptionally(new CommandRefusedException(
                    refusal.commandId(), refusal.code(), refusal.field(), refusal.reason()));
        }
    }

    /**
     * Opens the reply queue for a transfer. Called before the first frame goes out, so a peer that answers
     * immediately cannot lose the answer.
     *
     * <p>Sized well above what the protocol can put in flight: a sender keeps four blocks unacknowledged, so
     * six frames is the most one transfer can queue at a time, and {@link #deliverTransfer} would have to
     * drop frames before a driver could ever mistake silence for slowness.
     */
    public BlockingQueue<TransferFrame> transfersFor(String transferId) {
        return transfers.computeIfAbsent(transferId, _ -> new ArrayBlockingQueue<>(64));
    }

    /**
     * Hands one decoded transfer frame to whoever is driving that transfer. Frames about a transfer nobody
     * is driving are dropped: a peer answering a transfer the control plane already gave up on is late, not
     * wrong, and keeping its frames would mean growing a queue per id forever.
     */
    public boolean deliverTransfer(TransferFrame reply) {
        BlockingQueue<TransferFrame> queue = transfers.get(reply.transferId());
        return queue != null && queue.offer(reply);
    }

    public void finishTransfer(String transferId) {
        transfers.remove(transferId);
    }

    /**
     * Marks every transfer still waiting on this session as dead, because no frame for it will ever arrive.
     *
     * <p>A driver cannot be interrupted, and a queue cannot be woken without putting something into it, so the
     * close puts one marker per in-flight transfer in its queue. Otherwise a sender learns its peer vanished
     * only by waiting out a reply deadline — reporting "the machine is slow" for "the machine is gone".
     */
    void abandonTransfers() {
        for (Map.Entry<String, BlockingQueue<TransferFrame>> queue : transfers.entrySet()) {
            BlockingQueue<TransferFrame> pending = queue.getValue();
            pending.clear();
            pending.add(new AgentSession.SessionGone(queue.getKey()));
        }
        transfers.clear();
    }

    /**
     * Cancels one transfer that this session is driving: wakes whoever is waiting on it and returns whether
     * there was anything to wake.
     *
     * <p>The answer matters. A cancel for an id nobody is driving would otherwise report success while doing
     * nothing, and the caller would have no way to tell "stopped" apart from "that finished an hour ago" —
     * the difference an operator acting on a stuck transfer cares about most.
     *
     * <p>Waking goes through the queue rather than a thread interrupt because the driver is parked in a
     * bounded poll it owns; putting the same frame the peer would send in it means there is one path out of
     * a wait, not two.
     */
    boolean cancelTransfer(String transferId, String reason) {
        BlockingQueue<TransferFrame> queue = transfers.get(transferId);
        return queue != null && queue.offer(new FileCancel(transferId, reason));
    }

    /**
     * Ends every Docker waiter on a session that has closed. A listing, an action, a pull and an image removal all
     * wait on a future that only a frame can complete; the socket that would have carried that frame is gone, so
     * leaving them parked reports "the machine is slow" for a machine that is no longer there. The pull's
     * progress sink goes with its future: a cancelled pull that kept receiving ticks would grow a map nobody
     * reads.
     */
    void abandonDocker() {
        DockerRejectedException gone = new DockerRejectedException(
                DockerRejectedException.Reason.SESSION_GONE, "agent " + agentName() + " closed its session");
        abandonAllDockerFamilies(gone);
        // A build has the same shape and the same sentence: the socket that would have carried its end is
        // gone, and the runner stops the work when it sees the session end.
        abandonBuilds(BuildRun.RUNNER_LOST);
        // A revision poll has no transcript and no row to fall back on: the scheduler must hear that the
        // answer will never arrive, or its scan waits out a deadline for a machine that is no longer there.
        AgentUnreachableException goneSvnInfo = new AgentUnreachableException(
                "runner " + agentName() + " closed its session before answering svn info");
        failAllSvnInfos(goneSvnInfo);
    }

    /**
     * Ends every service waiter on a session that has closed. A definition ack and an action result travel on the
     * same socket as everything above; parking on them after the close would report a slow machine instead of a
     * machine that is no longer there. The definition row stands either way - the reconcile on the next connect
     * re-delivers it - so the failure is the caller's answer, not a lost write.
     */
    void abandonServices() {
        AgentUnreachableException gone = new AgentUnreachableException("agent " + agentName() + " closed its session");
        abandonAllServiceFamilies(gone);
    }
}
