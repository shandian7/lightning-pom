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

import com.lightningpom.core.build.BuildListener;
import com.lightningpom.protocol.BuildEnd;
import com.lightningpom.protocol.BuildLogChunk;
import java.util.Objects;

/**
 * One open build: its listener and the one terminal that ends it. The monitor keeps a chunk that raced an
 * end from arriving after the listener was told the run finished; the listener is the gateway's wrapper,
 * not the operator's code, and these callbacks run on the frame pump's own thread.
 */
final class BuildWaiter {

    private final BuildListener listener;
    private boolean terminated;

    BuildWaiter(BuildListener listener) {
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    synchronized void chunk(BuildLogChunk chunk) {
        if (!terminated) {
            listener.chunk(chunk);
        }
    }

    synchronized void ended(BuildEnd end) {
        if (terminated) {
            return;
        }
        terminated = true;
        listener.ended(
                end.exitCode(), end.failed(), end.logTruncated(), end.commitSha(), end.sourceRevision(), end.skipped());
    }

    synchronized void lost(String reason) {
        if (terminated) {
            return;
        }
        terminated = true;
        listener.lost(reason);
    }
}
