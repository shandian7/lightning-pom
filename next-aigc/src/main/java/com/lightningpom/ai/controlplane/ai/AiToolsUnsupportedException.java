package com.lightningpom.ai.controlplane.ai;

/** The selected model/provider configuration cannot enter the function-calling path. */
public final class AiToolsUnsupportedException extends RuntimeException {

    public AiToolsUnsupportedException(String message) {
        super(message);
    }
}
