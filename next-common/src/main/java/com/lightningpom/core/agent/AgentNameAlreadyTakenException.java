package com.lightningpom.core.agent;

public class AgentNameAlreadyTakenException extends RuntimeException {

    public AgentNameAlreadyTakenException(String message) {
        super(message);
    }
}
