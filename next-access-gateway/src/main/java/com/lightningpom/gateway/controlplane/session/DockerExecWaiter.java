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
package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.protocol.DockerExecStream;
import java.util.Objects;

/**
 * One open exec session: its listener, and the one terminal that ends it. The monitor keeps an output that
 * raced an exit from arriving after the listener was told the process ended; the listener is application
 * code, so it must not block, and these callbacks run on the frame pump's own thread.
 */
final class DockerExecWaiter {

    private final DockerExecListener listener;
    private boolean terminated;

    DockerExecWaiter(DockerExecListener listener) {
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    synchronized void output(DockerExecStream stream, String text) {
        if (!terminated) {
            listener.output(stream, text);
        }
    }

    synchronized void exit(int exitCode) {
        if (terminated) {
            return;
        }
        terminated = true;
        listener.exit(exitCode);
    }

    synchronized void failed(String reason) {
        if (terminated) {
            return;
        }
        terminated = true;
        listener.failed(reason);
    }
}
