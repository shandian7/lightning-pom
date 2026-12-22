package com.lightningpom.core.service;

/**
 * One bounded answer about a service's output (M14-4). The text is the newest lines the agent could read within
 * its byte budget; {@code truncated} says older lines exist beyond the answer, so the control plane never presents
 * a tail as the whole history.
 */
public record ServiceLogTail(String text, boolean truncated, int lines) {

    public ServiceLogTail {
        if (text == null) {
            throw new IllegalArgumentException("a log tail carries its text");
        }
        if (lines < 0) {
            throw new IllegalArgumentException("lines cannot be negative");
        }
    }
}
