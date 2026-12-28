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

import com.github.dockerjava.api.model.Frame;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.DockerDaemon;
import java.nio.charset.StandardCharsets;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Turns engine log frames into text chunks for the session's log listener, until cancelled. */
final class LogCallback extends StreamCallback {

    private final Consumer<DockerDaemon.LogChunk> chunks;
    private final BooleanSupplier cancelled;

    LogCallback(Consumer<DockerDaemon.LogChunk> chunks, BooleanSupplier cancelled) {
        this.chunks = chunks;
        this.cancelled = cancelled;
    }

    @Override
    public void onNext(Frame frame) {
        if (stopped() || cancelled.getAsBoolean()) {
            return;
        }
        byte[] payload = frame.getPayload();
        if (payload == null || payload.length == 0) {
            return;
        }
        String text = new String(payload, StandardCharsets.UTF_8);
        if (text.isEmpty()) {
            return;
        }
        try {
            chunks.accept(new DockerDaemon.LogChunk(text));
        } catch (RuntimeException e) {
            // The consumer failed (a dead session, a full outbox). Stop the engine stream before the
            // exception travels up, or docker-java would keep reading into a socket nobody drains.
            breakWith(e);
            Failures.rethrow(e);
        }
    }
}
