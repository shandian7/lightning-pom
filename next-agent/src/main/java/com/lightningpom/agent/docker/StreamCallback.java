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

import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.model.Frame;
import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;

/**
 * The base of the hand-written engine stream callbacks, with its own completion latch. Written by hand instead
 * of extending {@code ResultCallbackTemplate} because the timed {@code awaitCompletion} closes the callback even
 * when it times out - exactly the wrong behaviour for a stream that is supposed to stay open - and because the
 * template's start latch is never counted down by an error, which would hang the failure path.
 */
abstract class StreamCallback implements ResultCallback<Frame> {

    private final CountDownLatch finished = new CountDownLatch(1);
    private volatile Throwable failure;
    private volatile boolean closed;
    private Closeable stream;

    final boolean stopped() {
        return closed;
    }

    final void breakWith(RuntimeException e) {
        failure = e;
        close();
    }

    @Override
    public final synchronized void onStart(Closeable incoming) {
        stream = incoming;
        if (closed) {
            closeQuietly(incoming);
        }
    }

    @Override
    public final void onError(Throwable error) {
        if (failure == null) {
            failure = error;
        }
        close();
    }

    @Override
    public final void onComplete() {
        close();
    }

    @Override
    public final synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (stream != null) {
            closeQuietly(stream);
        }
        finished.countDown();
    }

    final void await() throws InterruptedException {
        finished.await();
    }

    final Throwable failure() {
        return failure;
    }

    static void closeQuietly(Closeable closeable) {
        try {
            closeable.close();
        } catch (IOException | RuntimeException bestEffortFailure) {
            // The engine already closed it, or the transport died first; either way nothing is reading.

            System.getLogger(StreamCallback.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
