package com.lightningpom.core.port;

/**
 * The id names a roster row that is not a dispatchable machine - it is a build runner, which takes build
 * sessions and answers nothing else (M7-2). Nothing was sent: the refusal is the answer, not a delivery
 * failure, so it is a conflict the caller can act on rather than the gateway-level error a session that
 * reached the wire would produce. The frame guard on the session keeps the same rule as defence in depth;
 * this layer answers first, with a reason instead of a protocol refusal.
 */
public class AgentNotDispatchableException extends IllegalStateException {

    public AgentNotDispatchableException(String message) {
        super(message);
    }
}
