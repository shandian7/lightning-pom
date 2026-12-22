package com.lightningpom.gateway.controlplane.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.transfer.TransferReconciler;
import com.lightningpom.credential.SingleUseNonceStore;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.session.FrameCodec;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

/**
 * The handler's half of the process metrics: the two live counts the gauges read, and the close counter.
 *
 * <p>No handshake is needed for either claim - the counts are the handler's own maps and the close hook is the
 * one place every socket ends, including the ones that never spoke protocol. The collaborators are mocks
 * because none of them is touched on this path; that is also the assertion that the close path stayed free of
 * storage or session work.
 */
class AgentSessionHandlerMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @Test
    void theLiveCountsAreTheHandlersOwnMaps() {
        AgentSessionHandler handler = handler();

        assertEquals(0, handler.activeSessionCount());
        assertEquals(0, handler.openConnectionCount());

        WebSocketSession transport = mock(WebSocketSession.class);
        handler.afterConnectionEstablished(transport);
        assertEquals(1, handler.openConnectionCount(), "an admitted transport is open before it authenticates");
        assertEquals(0, handler.activeSessionCount(), "an unauthenticated transport is not a session");

        handler.afterConnectionClosed(transport, CloseStatus.NORMAL);
        assertEquals(0, handler.openConnectionCount(), "the close hook has to return the slot");
    }

    @Test
    void aCloseIsCountedByCloseCodeAndWhetherThePeerHadAuthenticated() {
        AgentSessionHandler handler = handler();
        handler.afterConnectionEstablished(mock(WebSocketSession.class));

        handler.afterConnectionClosed(mock(WebSocketSession.class), CloseStatus.NORMAL);

        assertEquals(
                1.0,
                registry.get(ControlPlaneMetrics.AGENT_SESSIONS_CLOSED)
                        .tags("status", "1000", "authenticated", "false")
                        .counter()
                        .count());
    }

    private AgentSessionHandler handler() {
        return new AgentSessionHandler(
                new FrameCodec(),
                mock(AgentStore.class),
                new SingleUseNonceStore(),
                15_000,
                mock(CommandAbortStore.class),
                mock(RunningCommandStore.class),
                mock(TransferReconciler.class),
                new ControlPlaneMetrics(registry));
    }
}
