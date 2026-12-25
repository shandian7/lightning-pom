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
package com.lightningpom.controlplane.session;

import static org.awaitility.Awaitility.await;

import com.lightningpom.core.AgentId;
import com.lightningpom.gateway.controlplane.session.AgentSession;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.protocol.Base64Bytes;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FileOpen;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.TransferFrame;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Puts file-transfer frames on a live agent session by hand, one at a time, without the push gateway.
 *
 * <p>It exists for one class of evidence the production path cannot produce. The gateway computes each block's
 * digest from the bytes it is about to send, so a transfer driven through it <em>cannot</em> carry a block that
 * disagrees with its own digest — which means "a tampered block is refused" was only ever testable at unit
 * level, on a receiver built by hand. Every byte that matters here still crosses a real socket, lands on real
 * disk and is checked by the agent's own receiver; only the sender is honest-to-goodness dishonest.
 *
 * <p>It sits in this package because {@link AgentSession#send} and {@link AgentSession#transfersFor} are
 * package-private on purpose: writing to a session belongs to whoever drives a transfer, and widening them for
 * tests would put an unguarded {@code send} on the production surface of a class whose whole job is to be the
 * one place frames go out. A test that needs to misbehave should misbehave through a named seam it can see.
 * If this ever stops compiling — a module boundary, a refactor — the seam to widen is {@code send}, never the
 * underlying {@code WebSocketSession}, which the session deliberately wraps in a concurrency guard.
 *
 * <p>The reply queue is registered in the constructor, before any frame goes out, for the reason the gateway
 * gives: replies are routed by transfer id and dropped when nobody is driving that id, so a raw sender that
 * forgot this step would not fail — it would wait thirty seconds and call that a refusal.
 */
public final class RawTransferFrames {

    private static final long REPLY_TIMEOUT_MILLIS = 30_000;

    private final AgentSession session;
    private final String transferId;
    private final BlockingQueue<TransferFrame> replies;

    private RawTransferFrames(AgentSession session, String transferId) {
        this.session = session;
        this.transferId = transferId;
        this.replies = session.transfersFor(transferId);
    }

    /**
     * Waits for the agent's session to appear and authenticate. The handshake is the agent's own work and runs
     * on its own threads, so "connected" and "the control plane can write to it" are two moments.
     */
    public static RawTransferFrames drive(AgentSessionHandler handler, AgentId agent, String transferId) {
        await().atMost(Duration.ofMillis(REPLY_TIMEOUT_MILLIS))
                .pollInterval(Duration.ofMillis(20))
                .alias("agent " + agent + " reaches an authenticated session")
                .until(() -> handler.sessionFor(agent)
                        .map(AgentSession::isAuthenticated)
                        .orElse(false));
        return new RawTransferFrames(handler.sessionFor(agent).orElseThrow(), transferId);
    }

    public void open(FileOpen open) {
        session.send(MsgType.FILE_OPEN, open);
    }

    /**
     * Sends {@code bytes} under the digest {@code declaredDigest}, which is exactly the tamper: nothing here
     * checks that the two agree, because a sender that could not lie would not be a test of the receiver.
     */
    public void chunk(int index, OpaqueBytes declaredDigest, byte[] bytes) {
        session.send(MsgType.FILE_CHUNK, new FileChunk(transferId, index, declaredDigest, Base64Bytes.of(bytes)));
    }

    public void close(long totalBytes, OpaqueBytes declaredFileDigest) {
        session.send(MsgType.FILE_CLOSE, new FileClose(transferId, totalBytes, declaredFileDigest));
    }

    /**
     * Whatever the peer answers next, without filtering. The refusal tests want to see an acknowledgement for
     * the tampered block <em>as a failure</em>, and a filtered await would hide it behind a timeout.
     */
    public TransferFrame awaitAnyReply() {
        TransferFrame reply = take();
        if (reply instanceof AgentSession.SessionGone gone) {
            throw new AssertionError("the session closed while transfer " + gone.transferId() + " was open");
        }
        return reply;
    }

    /**
     * Reads replies until one of {@code type} arrives, and refuses to call anything else the answer. A peer
     * that answers a {@code FILE_OPEN} with a terminal frame is telling the driver something the driver must not
     * step over on the way to the type it expected.
     */
    public <T extends TransferFrame> T awaitReply(Class<T> type) {
        for (int seen = 0; seen < 32; seen++) {
            TransferFrame reply = awaitAnyReply();
            if (type.isInstance(reply)) {
                return type.cast(reply);
            }
        }
        throw new AssertionError(
                "no " + type.getSimpleName() + " among the first 32 replies for transfer " + transferId);
    }

    /** Ends the driver's interest in this transfer, the way the gateway's {@code finally} block does. */
    public void release() {
        session.finishTransfer(transferId);
    }

    private TransferFrame take() {
        try {
            TransferFrame reply = replies.poll(REPLY_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            if (reply == null) {
                throw new AssertionError("the agent answered nothing about transfer " + transferId + " in "
                        + REPLY_TIMEOUT_MILLIS + "ms; a refusal that never arrives is not a refusal");
            }
            return reply;
        } catch (InterruptedException waiting) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted waiting for a reply", waiting);
        }
    }
}
