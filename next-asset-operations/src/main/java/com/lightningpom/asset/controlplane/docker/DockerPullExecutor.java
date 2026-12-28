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
        workers.execute(task);
    }

    @Override
    public void close() {
        workers.shutdownNow();
    }
}
