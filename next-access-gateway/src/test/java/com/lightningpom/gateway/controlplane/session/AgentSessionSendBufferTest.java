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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.ErrorFrame;
import com.lightningpom.protocol.FileAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.protocol.TransferFrame;
import com.lightningpom.session.FrameCodec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketExtension;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.SessionLimitExceededException;

/**
 * The queue budget behind an agent session, pinned against a peer that stops reading.
 *
 * <p>What this is really about: {@code ConcurrentWebSocketSessionDecorator} refuses to buffer beyond its
 * limit, and the limit it used to be handed was {@link FrameCodec#MAX_FRAME_CHARS} — the cap for a single
 * inbound frame. The frame in flight is not counted, so a budget of one frame holds one queued frame: the
 * <em>second</em> one to queue behind a slow send trips the limit.
 *
 * <p>What happens then is worse than a closed socket, and the mechanism test below pins it: the overflow
 * throws {@code SessionLimitExceededException} and marks the session permanently — every later send,
 * including the heartbeat answer and the next command dispatch, is <em>silently dropped</em>. The agent
 * stays connected and deaf, and only the one exception says so.
 */
class AgentSessionSendBufferTest {

    private static final FrameCodec CODEC = new FrameCodec();

    /**
     * Sizes chosen so that each frame is legal on its own (under the single-frame cap) while three of them
     * together are more than one frame — which is precisely the difference between a frame cap and a queue
     * budget.
     */
    private static final int[] FRAME_FILLERS = {200_000, 190_000, 180_000};

    @Test
    void threeFramesBehindASlowSendStayWithinTheQueueBudget() throws Exception {
        for (int filler : FRAME_FILLERS) {
            assertTrue(
                    encoded(filler).length() < FrameCodec.MAX_FRAME_CHARS,
                    "a test frame must be legal on its own: filler " + filler);
        }

        StalledSession delegate = new StalledSession();
        AgentSession session = new AgentSession(CODEC, "session-1", agent(), delegate);

        // The first send is the one that occupies the delegate; it drains the queue when it finishes.
        Thread first = Thread.ofVirtual().start(() -> session.send(MsgType.ERROR, body(FRAME_FILLERS[0])));
        delegate.awaitBlocked();

        session.send(MsgType.ERROR, body(FRAME_FILLERS[1]));
        session.send(MsgType.ERROR, body(FRAME_FILLERS[2]));

        delegate.release();
        first.join(Duration.ofSeconds(10));
        session.send(MsgType.ERROR, body(10));

        List<Integer> delivered = delegate.payloadLengths();
        assertEquals(4, delivered.size(), "every frame reached the peer");
        assertTrue(
                delivered.getFirst() > delivered.get(1)
                        && delivered.get(1) > delivered.get(2)
                        && delivered.get(2) > delivered.get(3),
                "the queued frames arrived in the order they were sent, not scrambled: " + delivered);
    }

    /**
     * The mechanism the separate constant exists for. Three frames of the same sizes are sent against a
     * budget of one maximal frame: the first queueing is still within it, the second trips it, and
     * everything after that is dropped without a word — the peer stays connected and stops receiving.
     */
    @Test
    void aBudgetOfOneFrameLeavesTheSessionConnectedAndDeaf() throws Exception {
        StalledSession delegate = new StalledSession();
        WebSocketSession oneFrameBudget =
                new ConcurrentWebSocketSessionDecorator(delegate, 5_000, FrameCodec.MAX_FRAME_CHARS);

        Thread first = Thread.ofVirtual().start(() -> sendQuietly(oneFrameBudget, encoded(FRAME_FILLERS[0])));
        delegate.awaitBlocked();

        // One frame queued behind the stalled send still fits in a budget of one frame.
        sendQuietly(oneFrameBudget, encoded(FRAME_FILLERS[1]));

        SessionLimitExceededException trip = assertThrows(
                SessionLimitExceededException.class,
                () -> oneFrameBudget.sendMessage(new TextMessage(encoded(FRAME_FILLERS[2]))));
        assertEquals(CloseStatus.SESSION_NOT_RELIABLE, trip.getStatus());

        delegate.release();
        first.join(Duration.ofSeconds(10));

        oneFrameBudget.sendMessage(new TextMessage(encoded(10)));
        assertEquals(
                1,
                delegate.payloadLengths().size(),
                "after the limit tripped the session is marked and further sends are silently dropped");
        assertTrue(
                delegate.payloadLengths().getFirst() > FRAME_FILLERS[1],
                "only the frame that was already in flight reached the peer");
    }

    /**
     * The notice a blocked sender needs, pinned where no socket is involved. Without it the only way a driver
     * learns that its peer vanished is by waiting out a reply deadline, and a deadline reports "slow" about a
     * machine that is gone — which is the difference between retrying and calling somebody.
     */
    @Test
    void abandoningASessionWakesEveryInFlightDriverAndLeavesNoQueueToRegrow() {
        AgentSession session = new AgentSession(CODEC, "session-2", agent(), new StalledSession());
        BlockingQueue<TransferFrame> push = session.transfersFor("t-push");
        BlockingQueue<TransferFrame> pull = session.transfersFor("t-pull");

        session.abandonTransfers();

        assertEquals(1, push.size(), "the driver of t-push has to be woken, not left polling");
        assertEquals(1, pull.size());
        assertEquals("t-push", push.poll().transferId(), "the marker names its own transfer, not another");
        assertEquals("t-pull", pull.poll().transferId());

        assertFalse(
                session.deliverTransfer(new FileAck("t-push", 3, 4096)),
                "the queues are dropped with the session, so a late answer cannot make the map grow again");
    }

    private static void sendQuietly(WebSocketSession session, String payload) {
        try {
            session.sendMessage(new TextMessage(payload));
        } catch (SessionLimitExceededException e) {
            throw new AssertionError("this frame was expected to fit in the queue budget", e);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String encoded(int fillerChars) {
        return CODEC.encode(ProtocolVersion.CURRENT, MsgType.ERROR, 1, Instant.now(), body(fillerChars));
    }

    private static ErrorFrame body(int fillerChars) {
        return new ErrorFrame(ErrorCode.OK, "x".repeat(fillerChars), null);
    }

    private static AgentRecord agent() {
        Instant now = Instant.now();
        return new AgentRecord(AgentId.random(), TenantId.STANDALONE, "buffer-test", "key", "1.0.0", now, now, null);
    }

    /**
     * A session whose peer stops reading: the first {@code sendMessage} parks until the test releases it,
     * so anything sent meanwhile has to sit in the decorator's queue.
     */
    private static final class StalledSession implements WebSocketSession {

        private final CountDownLatch blocked = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final List<Integer> payloads = Collections.synchronizedList(new ArrayList<>());
        private volatile boolean open = true;

        void awaitBlocked() throws InterruptedException {
            if (!blocked.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the first send never reached the delegate");
            }
        }

        void release() {
            release.countDown();
        }

        List<Integer> payloadLengths() {
            return List.copyOf(payloads);
        }

        @Override
        public void sendMessage(WebSocketMessage<?> message) throws IOException {
            if (blocked.getCount() == 0L) {
                payloads.add(message.getPayloadLength());
                return;
            }
            blocked.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while stalling the send", e);
            }
            payloads.add(message.getPayloadLength());
        }

        @Override
        public void close(CloseStatus status) {
            open = false;
        }

        @Override
        public void close() {
            close(CloseStatus.NORMAL);
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public String getId() {
            return "stalled";
        }

        @Override
        public URI getUri() {
            return URI.create("ws://127.0.0.1/api/v1/agent/session");
        }

        @Override
        public HttpHeaders getHandshakeHeaders() {
            return new HttpHeaders();
        }

        @Override
        public Map<String, Object> getAttributes() {
            return Map.of();
        }

        @Override
        public Principal getPrincipal() {
            return null;
        }

        @Override
        public InetSocketAddress getLocalAddress() {
            return new InetSocketAddress("127.0.0.1", 0);
        }

        @Override
        public InetSocketAddress getRemoteAddress() {
            return new InetSocketAddress("127.0.0.1", 0);
        }

        @Override
        public String getAcceptedProtocol() {
            return null;
        }

        @Override
        public void setTextMessageSizeLimit(int messageSizeLimit) {
            // The decorator never asks; nothing here pretends to enforce it.
        }

        @Override
        public int getTextMessageSizeLimit() {
            return 0;
        }

        @Override
        public void setBinaryMessageSizeLimit(int messageSizeLimit) {
            // See setTextMessageSizeLimit.
        }

        @Override
        public int getBinaryMessageSizeLimit() {
            return 0;
        }

        @Override
        public List<WebSocketExtension> getExtensions() {
            return List.of();
        }
    }
}
