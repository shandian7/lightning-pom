package com.lightningpom.agent.session;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/**
 * The deadline on the one outstanding send the JDK websocket allows.
 *
 * <p>Without it a peer that stops reading parks {@code sendLock} forever, and every command result, heartbeat
 * and transfer frame this machine still owes parks behind it. The deadline path is proven here without a
 * socket: the transport is a fake whose send never completes, and the observable is that it was aborted rather
 * than left pending.
 */
class AgentSessionSendDeadlineTest {

    @Test
    void aSendThatNeverCompletesAbortsTheTransportInsteadOfWaitingForever() {
        StalledSend transport = new StalledSend();

        IllegalStateException abandoned = assertThrows(
                IllegalStateException.class,
                () -> AgentSessionClient.sendWithDeadline(transport, "{\"type\":\"HEARTBEAT\"}", 25));

        assertTrue(abandoned.getMessage().contains("25 ms"), abandoned.getMessage());
        assertTrue(
                transport.aborted,
                "a stalled send must abort the transport: the JDK websocket allows only one outstanding send, so"
                        + " leaving it pending would hold the send lock for the rest of this process");
    }

    /**
     * A transport whose single allowed send never completes — the shape of a peer that stopped reading. Only
     * {@code sendText} and {@code abort} are reached by the code under test; every other operation is not part
     * of the deadline path and says so.
     */
    private static final class StalledSend implements WebSocket {

        private final CompletableFuture<WebSocket> never = new CompletableFuture<>();
        private volatile boolean aborted;

        @Override
        public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) {
            return never;
        }

        @Override
        public void abort() {
            aborted = true;
        }

        @Override
        public void request(long n) {
            throw new UnsupportedOperationException("not reached by the deadline path");
        }

        @Override
        public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) {
            throw new UnsupportedOperationException("not reached by the deadline path");
        }

        @Override
        public CompletableFuture<WebSocket> sendPing(ByteBuffer message) {
            throw new UnsupportedOperationException("not reached by the deadline path");
        }

        @Override
        public CompletableFuture<WebSocket> sendPong(ByteBuffer message) {
            throw new UnsupportedOperationException("not reached by the deadline path");
        }

        @Override
        public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) {
            throw new UnsupportedOperationException("not reached by the deadline path");
        }

        @Override
        public String getSubprotocol() {
            throw new UnsupportedOperationException("not reached by the deadline path");
        }

        @Override
        public boolean isOutputClosed() {
            throw new UnsupportedOperationException("not reached by the deadline path");
        }

        @Override
        public boolean isInputClosed() {
            throw new UnsupportedOperationException("not reached by the deadline path");
        }
    }
}
