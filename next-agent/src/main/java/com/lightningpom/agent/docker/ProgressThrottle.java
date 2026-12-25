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
package com.lightningpom.agent.docker;

import com.lightningpom.core.port.DockerDaemon;
import java.util.function.Consumer;

/**
 * Rate-limits pull progress ticks: a tick inside a closed window is held as pending and only the last state
 * that arrived inside the window is sent when it opens, so a fast pull does not flood the session with frames.
 */
final class ProgressThrottle {

    private static final long INTERVAL_MILLIS = 500;

    private final Consumer<DockerDaemon.Progress> sink;
    private DockerDaemon.Progress pending;
    private long lastAtNanos;

    ProgressThrottle(Consumer<DockerDaemon.Progress> sink) {
        this.sink = sink;
    }

    void tick(String status, long current, long total) {
        pending = new DockerDaemon.Progress(status, current, total);
        long now = System.nanoTime();
        if (lastAtNanos != 0 && now - lastAtNanos < INTERVAL_MILLIS * 1_000_000L) {
            return;
        }
        flush(now);
    }

    /** Sends the last state that arrived inside a closed window; a no-op when nothing is pending. */
    void flush() {
        flush(System.nanoTime());
    }

    private void flush(long now) {
        DockerDaemon.Progress next = pending;
        if (next == null) {
            return;
        }
        pending = null;
        lastAtNanos = now;
        sink.accept(next);
    }
}
