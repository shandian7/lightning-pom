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
package com.lightningpom.agent.session;

import com.lightningpom.core.port.DockerDaemon;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One live exec: the cancel flag the engine polls, the ordered stdin queue, the code the exit consumer
 * reported, and the session's end state. Separate from {@link ActiveLogState} because the two caps are separate.
 */
final class ActiveExecState {

    static final int STDIN_MAX_ITEMS = 256;

    /** One mebibyte queued but not yet written; the count alone cannot bound a paste-sized write. */
    static final long STDIN_MAX_BYTES = 1024L * 1024L;

    final String requestId;
    final AtomicBoolean cancelled = new AtomicBoolean();
    final BlockingQueue<StdinCommand> stdin = new LinkedBlockingQueue<>(STDIN_MAX_ITEMS);
    final AtomicLong stdinBytes = new AtomicLong();
    final AtomicReference<Integer> exitCode = new AtomicReference<>();
    volatile DockerDaemon.ExecSession session;
    volatile Thread stdinPump;
    volatile boolean stdinClosed;
    volatile boolean ended;
    volatile boolean sendFailed;
    volatile RuntimeException stdinFailure;

    ActiveExecState(String requestId) {
        this.requestId = requestId;
    }

    /**
     * Queues one write under both bounds, returning false when either is crossed. The bytes are
     * accounted when the pump takes the write, so the budget tracks what is genuinely still queued.
     */
    boolean offerStdin(StdinCommand command) {
        long bytes = command.text() == null ? 0 : command.text().length();
        if (stdinBytes.get() + bytes > STDIN_MAX_BYTES) {
            return false;
        }
        if (stdin.remainingCapacity() <= 1) {
            // One slot stays reserved for the end marker closeExec must be able to enqueue in order.
            return false;
        }
        if (!stdin.offer(command)) {
            return false;
        }
        stdinBytes.addAndGet(bytes);
        return true;
    }

    void reportExit(int code) {
        exitCode.compareAndSet(null, code);
    }

    /** One stdin action, queued in the order the control plane sent it; end-of-input is its own element. */
    record StdinCommand(String text, boolean endOfInput) {

        static StdinCommand input(String text) {
            return new StdinCommand(text, false);
        }

        static StdinCommand end() {
            return new StdinCommand(null, true);
        }
    }
}
