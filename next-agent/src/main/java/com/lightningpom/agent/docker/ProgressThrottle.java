package com.lightningpom.agent.docker;

import com.lightningpom.core.port.DockerDaemon;
import java.util.function.Consumer;

/**
 * Rate-limits pull progress ticks: a tick inside a closed window is held as pending and only the last state
 * that arrived inside the window is sent when it opens, so a fast pull does not flood the session with frames.
 */
final class ProgressThrottle {

    private static final long INTERVAL_MILLIS = 500;

    private final Consumer<DockerDaemon.Progress> sink;
    private DockerDaemon.Progress pending;
    private long lastAtNanos;

    ProgressThrottle(Consumer<DockerDaemon.Progress> sink) {
        this.sink = sink;
    }

    void tick(String status, long current, long total) {
        pending = new DockerDaemon.Progress(status, current, total);
        long now = System.nanoTime();
        if (lastAtNanos != 0 && now - lastAtNanos < INTERVAL_MILLIS * 1_000_000L) {
            return;
        }
        flush(now);
    }

    /** Sends the last state that arrived inside a closed window; a no-op when nothing is pending. */
    void flush() {
        flush(System.nanoTime());
    }

    private void flush(long now) {
        DockerDaemon.Progress next = pending;
        if (next == null) {
            return;
        }
        pending = null;
        lastAtNanos = now;
        sink.accept(next);
    }
}
