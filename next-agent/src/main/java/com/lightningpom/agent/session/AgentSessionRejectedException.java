package com.lightningpom.agent.session;

/** A definitive control-plane refusal, as opposed to a transport failure that may be retried. */
public class AgentSessionRejectedException extends IllegalStateException {

    public AgentSessionRejectedException(String message) {
        super(message);
    }
}
