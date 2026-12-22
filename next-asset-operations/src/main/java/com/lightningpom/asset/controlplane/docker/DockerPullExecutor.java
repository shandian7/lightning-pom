package com.lightningpom.asset.controlplane.docker;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The workers a pull runs on. One virtual thread per pull, named nowhere: a pull is mostly waiting on a
 * socket, and the HTTP request that started it must return before the first layer arrives.
 *
 * <p>A wrapper rather than an {@code ExecutorService} bean so it cannot be mistaken for the application's
 * task executor, and {@link #close()} so shutdown interrupts pulls instead of leaving them sending into a
 * closing session.
 */
public final class DockerPullExecutor implements AutoCloseable {

    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

    public void submit(Runnable task) {
        workers.submit(task);
    }

    @Override
    public void close() {
        workers.shutdownNow();
    }
}
