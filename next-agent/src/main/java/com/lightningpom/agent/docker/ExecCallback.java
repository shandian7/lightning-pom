package com.lightningpom.agent.docker;

import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.StreamType;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.protocol.DockerExecStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/** Turns engine exec frames into pipe-tagged text for the session's exec listener. */
final class ExecCallback extends StreamCallback {

    private final Consumer<DockerDaemon.ExecOutput> output;

    ExecCallback(Consumer<DockerDaemon.ExecOutput> output) {
        this.output = output;
    }

    @Override
    public void onNext(Frame frame) {
        if (stopped()) {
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
        DockerExecStream pipe =
                frame.getStreamType() == StreamType.STDERR ? DockerExecStream.STDERR : DockerExecStream.STDOUT;
        try {
            output.accept(new DockerDaemon.ExecOutput(pipe, text));
        } catch (RuntimeException e) {
            // The consumer failed (a dead session, a failed send). Stop the engine stream before the
            // exception travels up, or docker-java keeps reading into a socket nobody drains.
            breakWith(e);
            throw e;
        }
    }
}
