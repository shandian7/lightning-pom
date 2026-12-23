package com.lightningpom.ai.controlplane.ai;

/** Cancellation state and active-resource handles for one user chat run. */
public interface AiStreamControl {

    boolean cancelled();

    /** The run closes every registered handle when it is cancelled or finished. Closing must be idempotent. */
    void registerCancellation(AutoCloseable handle);

    /** A control that never cancels, useful for non-interactive callers and tests. */
    AiStreamControl NONE = new AiStreamControl() {
        @Override
        public boolean cancelled() {
            return false;
        }

        @Override
        public void registerCancellation(AutoCloseable handle) {
            // There is no run to cancel. The stream's own try-with-resources still closes normally.
        }
    };
}
