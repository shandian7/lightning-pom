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
package com.lightningpom.controlplane.application;

import com.lightningpom.core.command.CommandRunExecutor;
import com.lightningpom.core.concurrency.BoundedContextExecutor;
import java.util.concurrent.Executors;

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
 * <p>The context contract - the request MDC crossing to the worker and the captured permission state - lives
 * in {@link BoundedContextExecutor}, which every other background entry point now shares.
 */
public final class VirtualThreadCommandRunExecutor implements CommandRunExecutor, AutoCloseable {

    public static final int DEFAULT_MAX_RUNNING = 256;

    private final BoundedContextExecutor delegate;

    public VirtualThreadCommandRunExecutor() {
        this(DEFAULT_MAX_RUNNING);
    }

    public VirtualThreadCommandRunExecutor(int maxRunning) {
        this.delegate = new BoundedContextExecutor(Executors.newVirtualThreadPerTaskExecutor(), maxRunning);
    }

    @Override
    public void submit(Runnable job) {
        delegate.execute(job);
    }

    @Override
    public void close() {
        delegate.close();
    }
}
