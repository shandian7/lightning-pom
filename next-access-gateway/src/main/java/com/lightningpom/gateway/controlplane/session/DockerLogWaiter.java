package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.protocol.DockerLogCloseReason;
import java.util.Objects;

/**
 * One open log stream: its listener, and the one terminal that ends it. The monitor is what keeps a chunk
 * that raced a close from arriving after the close; the listener itself is application code, so it must not
 * block, and the callback is what would otherwise hold the frame pump's own thread.
 */
final class DockerLogWaiter {

    private final DockerLogListener listener;
    private boolean terminated;

    DockerLogWaiter(DockerLogListener listener) {
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    synchronized void chunk(String text) {
        if (!terminated) {
            listener.chunk(text);
        }
    }

    synchronized void closed(DockerLogCloseReason reason) {
        if (terminated) {
            return;
        }
        terminated = true;
        listener.closed(reason);
    }

    synchronized void failed(String reason) {
        if (terminated) {
            return;
        }
        terminated = true;
        listener.failed(reason);
    }
}
