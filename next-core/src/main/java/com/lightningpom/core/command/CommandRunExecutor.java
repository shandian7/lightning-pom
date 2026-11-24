package com.lightningpom.core.command;

/** The control plane's background worker for a run whose request has already answered 202. */
public interface CommandRunExecutor {

    /** Queues one dispatch. Implementations must not run it on the caller's thread. */
    void submit(Runnable job);
}
