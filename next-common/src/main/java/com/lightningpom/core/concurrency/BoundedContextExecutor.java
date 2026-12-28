/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.core.concurrency;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * An executor that carries a submission's context into the worker and bounds how much of it runs at once.
 *
 * <p>Three things are otherwise re-implemented badly at every async boundary in the codebase: the request MDC
 * stops at the submitting thread, the permission context cannot cross a thread at all without an explicit
 * hand-off, and an unbounded fan-out lets one tenant's batch starve the machine. This class is the single place
 * where all three are handled, so a new background entry point gets them by default instead of by remembering.
 *
 * <p>The submitted task runs with the MDC that was bound <em>at submit time</em>, cleared again when it ends so a
 * reused worker never carries one task's map into the next. The permission state is captured the same way:
 * whatever the submitter had - a real snapshot or a named legacy permit - is what the worker binds, and nothing
 * leaks from the worker thread it lands on. Both halves live in {@link ContextSnapshot}; this class adds the
 * concurrency bound and the witnessed ending on top. A semaphore bounds concurrent execution; an over-cap task waits for a permit rather than being
 * refused, because virtual threads park cheaply. After {@link #close()} or {@link #shutdownNow()} the executor
 * refuses new work loudly instead of silently dropping it; the two endings differ only in how they treat work
 * already running - {@link #close()} waits for it, {@link #shutdownNow()} interrupts it.
 */
public final class BoundedContextExecutor implements Executor, AutoCloseable {

    private final ExecutorService workers;
    private final Semaphore running;
    private final AtomicBoolean closed = new AtomicBoolean();

    /**
     * @param workers    the executor that actually runs the tasks; the caller owns its thread factory
     * @param maxRunning concurrency bound; a dispatch past it waits for a permit
     */
    public BoundedContextExecutor(ExecutorService workers, int maxRunning) {
        if (maxRunning < 1) {
            throw new IllegalArgumentException("maxRunning must be at least 1");
        }
        this.workers = Objects.requireNonNull(workers);
        this.running = new Semaphore(maxRunning);
    }

    /** Hands {@code job} to the worker with this submission's context, bounded by the permit cap. */
    @Override
    public void execute(Runnable job) {
        if (closed.get()) {
            throw new RejectedExecutionException("the context executor is closed");
        }
        workers.execute(wrap(job));
    }

    /** Hands {@code job} over for a result, carrying this submission's context into the worker. */
    public <T> Future<T> submit(Callable<T> job) {
        // PermissionContext captures Runnable work only, so the value path rides the same wrapper as fire-and-forget.
        CompletableFuture<T> result = new CompletableFuture<>();
        execute(() -> {
            try {
                result.complete(job.call());
            } catch (Exception | Error failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    /**
     * A snapshot-carrying view of an executor whose owner throttles and ends it by other means: no permit cap,
     * no {@code close}/{@code shutdownNow} of its own. Submission after the underlying pool is shut down is
     * refused loudly instead of silently dropped.
     */
    public static Executor contextOnly(ExecutorService workers) {
        Objects.requireNonNull(workers);
        return job -> {
            if (workers.isShutdown()) {
                throw new RejectedExecutionException("the underlying executor is shut down");
            }
            workers.execute(ContextSnapshot.capture().wrap(job));
        };
    }

    /** Fire-and-collect form of {@link #execute(Runnable)} for callers that await the whole batch. */
    public Future<?> submit(Runnable job) {
        return submit(() -> {
            job.run();
            return null;
        });
    }

    private Runnable wrap(Runnable job) {
        // The snapshot is taken here, on the submitting thread; the worker only restores it.
        return ContextSnapshot.capture().wrap(() -> {
            try {
                running.acquire();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            try {
                job.run();
            } finally {
                running.release();
            }
        });
    }

    /** Whether {@link #close()} has been called; work submitted afterwards is refused. */
    public boolean isClosed() {
        return closed.get();
    }

    /** Lets work already submitted finish and waits for it; refuses anything submitted afterwards. */
    @Override
    public void close() {
        closed.set(true);
        // ExecutorService.close lets queued work finish and waits for it; it does not abandon in-flight tasks.
        workers.close();
    }

    /** Interrupts work already running and refuses anything submitted afterwards. */
    public void shutdownNow() {
        closed.set(true);
        workers.shutdownNow();
    }
}
