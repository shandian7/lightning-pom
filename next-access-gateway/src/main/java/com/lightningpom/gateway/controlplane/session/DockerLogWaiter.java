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

import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.protocol.DockerLogCloseReason;
import java.util.Objects;

/**
 * One open log stream: its listener, and the one terminal that ends it. The monitor is what keeps a chunk
 * that raced a close from arriving after the close; the listener itself is application code, so it must not
 * block, and the callback is what would otherwise hold the frame pump's own thread.
 */
final class DockerLogWaiter {

    private final DockerLogListener listener;
    private boolean terminated;

    DockerLogWaiter(DockerLogListener listener) {
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    synchronized void chunk(String text) {
        if (!terminated) {
            listener.chunk(text);
        }
    }

    synchronized void closed(DockerLogCloseReason reason) {
        if (terminated) {
            return;
        }
        terminated = true;
        listener.closed(reason);
    }

    synchronized void failed(String reason) {
        if (terminated) {
            return;
        }
        terminated = true;
        listener.failed(reason);
    }
}
