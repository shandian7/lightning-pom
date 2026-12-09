package com.lightningpom.controlplane.application;

import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.security.PermissionContext;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import org.slf4j.MDC;

/**
 * The production run worker: one virtual thread per dispatch. A command waits on a socket for as long as the
 * machine takes, so a platform thread per run would be the wrong currency; virtual threads make the wait
 * cheap. The executor is closed with the context, and {@link #submit} refuses after close rather than
 * silently dropping a run.
 *
 * <p>A semaphore bounds how many runs execute at once ({@code lightningpom.command.max-running}, default 256).
 * Virtual threads are cheap to park, so a dispatch over the cap waits for a permit rather than being refused;
 * the bound is on the concurrent socket waits and machine pressure, not on thread count. The cap is generous
 * on purpose: a run parked past the batch dispatcher's stale-queued window would be closed as lost, so the
 * default sits far above any normal fleet's concurrency.
 *
 * <p>The dispatching thread's MDC (the request correlation id) is carried into the worker, so the background
 * run's logs quote the same {@code X-Request-Id} as the request that asked for it.
 */
public final class VirtualThreadCommandRunExecutor implements CommandRunExecutor, AutoCloseable {

    public static final int DEFAULT_MAX_RUNNING = 256;

    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore running;

    public VirtualThreadCommandRunExecutor() {
        this(DEFAULT_MAX_RUNNING);
    }

    public VirtualThreadCommandRunExecutor(int maxRunning) {
        if (maxRunning < 1) {
            throw new IllegalArgumentException("maxRunning must be at least 1");
        }
        this.running = new Semaphore(maxRunning);
    }

    @Override
    public void submit(Runnable job) {
        Map<String, String> context = MDC.getCopyOfContextMap();
        // The run may be started from a scheduler (legacy permit) or a request (real snapshot); either way
        // whatever was bound here crosses to the worker instead of leaving it unbound and refused.
        workers.submit(PermissionContext.capture(() -> {
            if (context != null) {
                MDC.setContextMap(context);
            }
            try {
                running.acquire();
                try {
                    job.run();
                } finally {
                    running.release();
                }
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            } finally {
                MDC.clear();
            }
        }));
    }

    @Override
    public void close() {
        workers.close();
    }
}
