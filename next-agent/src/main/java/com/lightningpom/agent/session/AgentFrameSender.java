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
package com.lightningpom.agent.session;

import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.FrameCodec;
import java.net.http.WebSocket;
import java.time.Instant;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The outbound half of one agent session: encodes a frame, serializes the one outstanding send the JDK websocket
 * allows, and holds command results until the control plane has acknowledged the session.
 *
 * <p>Serialization is a {@link ReentrantLock}, not a monitor: command results arrive on virtual threads, and a
 * monitor held across {@code sendText(...).join()} would pin the carrier while the join parks (JDK 21); parking on
 * a lock leaves the carrier free.
 *
 * <p>The deadline on a send is what keeps a peer that stops reading from taking the session with it. Without one,
 * a send that never completes holds the lock forever and with it every command result, heartbeat and transfer
 * frame this machine still owes. Aborting the transport is what ends the session; the daemon reconnects.
 *
 * <p>A result that arrives before the handshake is acknowledged waits in a bounded outbox: the control plane would
 * otherwise correlate a result against a session it has not finished accepting. The queue is drained by the
 * lifecycle once the acknowledgement lands, under the same lock as any later send - and the entries wait
 * <em>unencoded</em>, because a sequence drawn on entry would sit behind the larger one a heartbeat drew on its
 * way out, and the stream would arrive backwards. Taking the sequence at flush time is what makes it true that
 * ordering cannot invert.
 *
 * <p>A full outbox drops its oldest entry rather than refusing the new one. The sender of a result - the command
 * thread - would otherwise take the exception, and the result the control plane can still recover from the
 * running-commands reconcile would be lost to a local stack trace instead.
 */
final class AgentFrameSender {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.session");

    /**
     * The control plane's send decorator gives up after five seconds; this side matches it. Without a
     * deadline, a peer that never completed a send held the send lock forever and with it every
     * command result, heartbeat and transfer frame this machine still owed.
     */
    private static final long SEND_TIMEOUT_MILLIS = 5_000;

    private final FrameCodec codec = new FrameCodec();
    private final AtomicLong seq = new AtomicLong();
    private final BlockingQueue<QueuedFrame> outbox = new ArrayBlockingQueue<>(64);
    private final ReentrantLock sendLock = new ReentrantLock();
    private final Supplier<WebSocket> socket;
    private final BooleanSupplier acknowledged;

    /**
     * @param socket the session's current transport, read at each send because a reconnect replaces it
     * @param acknowledged whether HELLO_ACK has landed; command results wait in the outbox until it has
     */
    AgentFrameSender(Supplier<WebSocket> socket, BooleanSupplier acknowledged) {
        this.socket = socket;
        this.acknowledged = acknowledged;
    }

    /** Sends one frame, or queues a command result until the handshake is acknowledged. */
    void send(MsgType type, Object body) {
        sendLock.lock();
        try {
            WebSocket current = socket.get();
            if (current == null) {
                throw new IllegalStateException("session is not open");
            }

            // Until the acknowledgement lands, results wait: the control plane would otherwise correlate a
            // result against a session it has not finished accepting. Unencoded, so the sequence is drawn
            // when the flush sends it - an entry that drew its sequence here would arrive behind the
            // heartbeat that drew a later one while it waited. A full queue gives up its oldest entry, the
            // one a recovery walk can still replace, rather than taking the failure out on the command.
            if (type == MsgType.COMMAND_RESULT && !acknowledged.getAsBoolean()) {
                QueuedFrame queued = new QueuedFrame(type, body);
                while (!outbox.offer(queued)) {
                    QueuedFrame oldest = outbox.poll();
                    if (oldest != null) {
                        LOG.log(
                                System.Logger.Level.WARNING,
                                "result outbox full; dropped the oldest result (" + commandIdOf(oldest)
                                        + ") - recoverable by the running-commands reconcile");
                    }
                }
                return;
            }

            sendWithDeadline(
                    current, codec.encode(ProtocolVersion.CURRENT, type, seq.incrementAndGet(), Instant.now(), body));
        } finally {
            sendLock.unlock();
        }
    }

    private static String commandIdOf(QueuedFrame frame) {
        return frame.body() instanceof CommandResult result ? "commandId=" + result.commandId() : "unidentified";
    }

    /** Returns after the outbox is empty; called once, right after the acknowledgement, on the opening thread. */
    void flushOutbox() {
        sendLock.lock();
        try {
            WebSocket current = socket.get();
            for (QueuedFrame queued = outbox.poll(); queued != null; queued = outbox.poll()) {
                if (current == null) {
                    outbox.add(queued);
                    throw new IllegalStateException("session closed before results could be sent");
                }
                // The flush is a send like any other, so it sits on the same deadline, and it draws the
                // sequence now: behind it there is nothing, and ahead of it everything already sent.
                sendWithDeadline(
                        current,
                        codec.encode(
                                ProtocolVersion.CURRENT,
                                queued.type(),
                                seq.incrementAndGet(),
                                Instant.now(),
                                queued.body()));
            }
        } finally {
            sendLock.unlock();
        }
    }

    /**
     * Sends a frame whose loss costs a progress tick rather than an answer. The failure is logged once at
     * debug: a session that is closing while a pull runs would otherwise fill the log with the same line.
     */
    void sendQuietly(MsgType type, Object body) {
        try {
            send(type, body);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.DEBUG, () -> "could not send " + type + " while pulling an image");
        }
    }

    /**
     * Sends one already-encoded frame and gives up after the production deadline.
     */
    static void sendWithDeadline(WebSocket current, String text) {
        sendWithDeadline(current, text, SEND_TIMEOUT_MILLIS);
    }

    /**
     * The deadline is a parameter so the abandoned-send path can be proven without waiting the production five
     * seconds; every production caller passes {@link #SEND_TIMEOUT_MILLIS}.
     */
    static void sendWithDeadline(WebSocket current, String text, long timeoutMillis) {
        try {
            current.sendText(text, true)
                    .orTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
                    .join();
        } catch (CompletionException stalled) {
            if (stalled.getCause() instanceof TimeoutException) {
                current.abort();
                throw new IllegalStateException(
                        "websocket send did not complete within " + timeoutMillis + " ms", stalled.getCause());
            }
            throw stalled;
        }
    }

    /** An entry waiting for the acknowledgement, kept unencoded so the flush draws its sequence. */
    private record QueuedFrame(MsgType type, Object body) {}
}
