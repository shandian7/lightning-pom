package com.lightningpom.ai.controlplane.ai;

/** A stable, browser-safe tool-chat refusal with the code carried by the SSE error event. */
public final class AiToolChatException extends RuntimeException {

    private final String code;

    public AiToolChatException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
