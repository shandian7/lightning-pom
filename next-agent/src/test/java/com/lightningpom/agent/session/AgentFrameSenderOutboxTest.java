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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.MsgType;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/**
 * The send queue's own two claims: a command result waits in the outbox until HELLO_ACK lands, and every other
 * frame goes out immediately. The wire tests prove the same thing through a real socket; this one names the rule
 * where it lives, so the extracted class can fail on its own before anybody reconnects it.
 *
 * <p>The transport is a recorder: it completes every send and keeps the encoded frame, which is what makes the
 * order and the types observable without a network.
 */
class AgentFrameSenderOutboxTest {

    private static final FrameCodec CODEC = new FrameCodec();

    @Test
    void aCommandResultWaitsForTheAcknowledgementWhileOtherFramesDoNot() {
        RecordingWebSocket transport = new RecordingWebSocket();
        AtomicBoolean acknowledged = new AtomicBoolean(false);
        AgentFrameSender sender = new AgentFrameSender(() -> transport, acknowledged::get);

        sender.send(MsgType.COMMAND_RESULT, new Probe("result-before-ack"));
        sender.send(MsgType.HEARTBEAT, new Probe("beat"));
        assertEquals(
                List.of(MsgType.HEARTBEAT),
                types(transport),
                "the control plane would correlate a result against a session it has not accepted, but a heartbeat"
                        + " is not correlated to the handshake");

        acknowledged.set(true);
        sender.flushOutbox();
        assertEquals(List.of(MsgType.HEARTBEAT, MsgType.COMMAND_RESULT), types(transport));
        assertEquals(
                "result-before-ack",
                CODEC.body(CODEC.decode(transport.texts.get(1)), Probe.class).value(),
                "the frame that was held is the frame that arrives");
    }

    @Test
    void queuedResultsFlushInTheOrderTheyWereProduced() {
        RecordingWebSocket transport = new RecordingWebSocket();
        AtomicBoolean acknowledged = new AtomicBoolean(false);
        AgentFrameSender sender = new AgentFrameSender(() -> transport, acknowledged::get);

        sender.send(MsgType.COMMAND_RESULT, new Probe("first"));
        sender.send(MsgType.COMMAND_RESULT, new Probe("second"));
        assertTrue(transport.texts.isEmpty(), "neither result may overtake the handshake");

        acknowledged.set(true);
        sender.flushOutbox();
        assertEquals(List.of(MsgType.COMMAND_RESULT, MsgType.COMMAND_RESULT), types(transport));
        assertEquals(
                "first",
                CODEC.body(CODEC.decode(transport.texts.get(0)), Probe.class).value());
        assertEquals(
                "second",
                CODEC.body(CODEC.decode(transport.texts.get(1)), Probe.class).value());
    }

    /**
     * The sequence is drawn at flush time, not on entry: a result that queued before the acknowledgement used
     * to carry the sequence it drew on arrival, while the heartbeat that followed drew a later one and went out
     * first - the stream arrived backwards, a heartbeat at seq+1 ahead of a result at seq. Every frame on the
     * wire now reads in the order it was sent.
     */
    @Test
    void aQueuedResultTakesItsSequenceAtFlushSoTheWireNeverGoesBackwards() {
        RecordingWebSocket transport = new RecordingWebSocket();
        AtomicBoolean acknowledged = new AtomicBoolean(false);
        AgentFrameSender sender = new AgentFrameSender(() -> transport, acknowledged::get);

        sender.send(MsgType.COMMAND_RESULT, new Probe("queued"));
        sender.send(MsgType.HEARTBEAT, new Probe("beat"));
        acknowledged.set(true);
        sender.flushOutbox();

        List<Long> sequences =
                transport.texts.stream().map(text -> CODEC.decode(text).seq()).toList();
        for (int i = 1; i < sequences.size(); i++) {
            assertTrue(
                    sequences.get(i) > sequences.get(i - 1),
                    "the wire goes backwards at frame " + i + ": " + sequences
                            + " - a sequence drawn on entry lands behind the later one a heartbeat drew");
        }
    }

    /**
     * A full outbox gives up its oldest entry instead of taking the failure out on the command thread: the
     * exception used to surface in the dispatch that produced the result, and the one result the control
     * plane could still recover from the running-commands reconcile was lost to a local stack trace. The
     * newest results are the ones kept, because they are the ones whose loss nobody can repair.
     */
    @Test
    void aFullOutboxDropsItsOldestEntryInsteadOfFailingTheCommand() {
        RecordingWebSocket transport = new RecordingWebSocket();
        AtomicBoolean acknowledged = new AtomicBoolean(false);
        AgentFrameSender sender = new AgentFrameSender(() -> transport, acknowledged::get);

        for (int i = 0; i < 65; i++) {
            sender.send(MsgType.COMMAND_RESULT, new Probe("result-" + i));
        }
        acknowledged.set(true);
        sender.flushOutbox();

        List<String> delivered = transport.texts.stream()
                .map(text -> CODEC.body(CODEC.decode(text), Probe.class).value())
                .toList();
        assertEquals(64, delivered.size(), "the outbox holds its bound, not one entry less");
        assertEquals(
                "result-64",
                delivered.getLast(),
                "the newest result survives; it is the one nobody can recover another way");
    }

    @Test
    void aSendWithoutATransportIsRefusedInsteadOfSilentlyDropped() {
        AgentFrameSender sender = new AgentFrameSender(() -> null, () -> true);

        IllegalStateException refused =
                assertThrows(IllegalStateException.class, () -> sender.send(MsgType.HEARTBEAT, new Probe("beat")));
        assertTrue(refused.getMessage().contains("not open"), refused.getMessage());
    }

    private static List<MsgType> types(RecordingWebSocket transport) {
        return transport.texts.stream()
                .map(text -> CODEC.decode(text))
                .map(DecodedFrame::type)
                .toList();
    }

    private record Probe(String value) {}

    /** A transport that accepts every send and records its text; only the send path is exercised here. */
    private static final class RecordingWebSocket implements WebSocket {

        private final List<String> texts = new ArrayList<>();

        @Override
        public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) {
            texts.add(data.toString());
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public void abort() {
            throw new AssertionError("a recording transport must not be aborted by a successful send");
        }

        @Override
        public void request(long n) {
            throw new UnsupportedOperationException("not reached by the send path");
        }

        @Override
        public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) {
            throw new UnsupportedOperationException("not reached by the send path");
        }

        @Override
        public CompletableFuture<WebSocket> sendPing(ByteBuffer message) {
            throw new UnsupportedOperationException("not reached by the send path");
        }

        @Override
        public CompletableFuture<WebSocket> sendPong(ByteBuffer message) {
            throw new UnsupportedOperationException("not reached by the send path");
        }

        @Override
        public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) {
            throw new UnsupportedOperationException("not reached by the send path");
        }

        @Override
        public String getSubprotocol() {
            throw new UnsupportedOperationException("not reached by the send path");
        }

        @Override
        public boolean isOutputClosed() {
            throw new UnsupportedOperationException("not reached by the send path");
        }

        @Override
        public boolean isInputClosed() {
            throw new UnsupportedOperationException("not reached by the send path");
        }
    }
}
