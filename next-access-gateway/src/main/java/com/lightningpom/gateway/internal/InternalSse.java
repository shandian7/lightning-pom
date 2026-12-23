package com.lightningpom.gateway.internal;

import java.io.IOException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Sends one named event on an SSE emitter whose reader may already have gone. */
final class InternalSse {

    private InternalSse() {}

    static void send(SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data));
        } catch (IOException | IllegalStateException gone) {
            // The reader disconnected; the emitter's completion callback owns closing the upstream stream.
        }
    }
}
