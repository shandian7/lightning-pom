package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.build.BuildListener;
import com.lightningpom.protocol.BuildEnd;
import com.lightningpom.protocol.BuildLogChunk;
import java.util.Objects;

/**
 * One open build: its listener and the one terminal that ends it. The monitor keeps a chunk that raced an
 * end from arriving after the listener was told the run finished; the listener is the gateway's wrapper,
 * not the operator's code, and these callbacks run on the frame pump's own thread.
 */
final class BuildWaiter {

    private final BuildListener listener;
    private boolean terminated;

    BuildWaiter(BuildListener listener) {
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    synchronized void chunk(BuildLogChunk chunk) {
        if (!terminated) {
            listener.chunk(chunk);
        }
    }

    synchronized void ended(BuildEnd end) {
        if (terminated) {
            return;
        }
        terminated = true;
        listener.ended(
                end.exitCode(), end.failed(), end.logTruncated(), end.commitSha(), end.sourceRevision(), end.skipped());
    }

    synchronized void lost(String reason) {
        if (terminated) {
            return;
        }
        terminated = true;
        listener.lost(reason);
    }
}
