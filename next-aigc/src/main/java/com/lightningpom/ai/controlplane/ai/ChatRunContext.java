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
package com.lightningpom.ai.controlplane.ai;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/** Explicit cancellation and resource state for one chat run. Not inherited through a thread local. */
public final class ChatRunContext implements AiStreamControl, AutoCloseable {

    private final String runId;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicBoolean finished = new AtomicBoolean();
    private final List<AutoCloseable> handles = new CopyOnWriteArrayList<>();

    public ChatRunContext(String runId) {
        this.runId = runId;
    }

    public String runId() {
        return runId;
    }

    @Override
    public boolean cancelled() {
        return cancelled.get();
    }

    public boolean finished() {
        return finished.get();
    }

    @Override
    public void registerCancellation(AutoCloseable handle) {
        if (handle == null) {
            return;
        }
        if (cancelled.get() || finished.get()) {
            close(handle);
            return;
        }
        handles.add(handle);
        if (cancelled.get() || finished.get()) {
            handles.remove(handle);
            close(handle);
        }
    }

    /** Stops active work but leaves {@code finished} false for audit distinction. */
    public void cancel() {
        if (cancelled.compareAndSet(false, true)) {
            closeHandles();
        }
    }

    /** Marks successful/terminal completion and releases every remaining handle. */
    public void finish() {
        if (finished.compareAndSet(false, true)) {
            closeHandles();
        }
    }

    @Override
    public void close() {
        finish();
    }

    private void closeHandles() {
        for (AutoCloseable handle : handles) {
            close(handle);
        }
        handles.clear();
    }

    private static void close(AutoCloseable handle) {
        try {
            handle.close();
        } catch (Exception ignored) {
            // Cancellation is best effort; the original terminal result must not be replaced by cleanup noise.

            System.getLogger(ChatRunContext.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", ignored);
        }
    }
}
