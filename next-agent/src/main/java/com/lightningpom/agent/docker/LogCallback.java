package com.lightningpom.agent.docker;

import com.github.dockerjava.api.model.Frame;
import com.lightningpom.core.port.DockerDaemon;
import java.nio.charset.StandardCharsets;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Turns engine log frames into text chunks for the session's log listener, until cancelled. */
final class LogCallback extends StreamCallback {

    private final Consumer<DockerDaemon.LogChunk> chunks;
    private final BooleanSupplier cancelled;

    LogCallback(Consumer<DockerDaemon.LogChunk> chunks, BooleanSupplier cancelled) {
        this.chunks = chunks;
        this.cancelled = cancelled;
    }

    @Override
    public void onNext(Frame frame) {
        if (stopped() || cancelled.getAsBoolean()) {
            return;
        }
        byte[] payload = frame.getPayload();
        if (payload == null || payload.length == 0) {
            return;
        }
        String text = new String(payload, StandardCharsets.UTF_8);
        if (text.isEmpty()) {
            return;
        }
        try {
            chunks.accept(new DockerDaemon.LogChunk(text));
        } catch (RuntimeException e) {
            // The consumer failed (a dead session, a full outbox). Stop the engine stream before the
            // exception travels up, or docker-java would keep reading into a socket nobody drains.
            breakWith(e);
            throw e;
        }
    }
}
