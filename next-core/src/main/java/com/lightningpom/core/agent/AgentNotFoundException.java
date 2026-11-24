package com.lightningpom.core.agent;

/** A machine id that is not in the caller's tenant. The HTTP answer is the same 404 as "no such id anywhere". */
public class AgentNotFoundException extends RuntimeException {

    public AgentNotFoundException(String message) {
        super(message);
    }
}
