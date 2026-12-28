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
import com.github.dockerjava.api.model.StreamType;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.protocol.DockerExecStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/** Turns engine exec frames into pipe-tagged text for the session's exec listener. */
final class ExecCallback extends StreamCallback {

    private final Consumer<DockerDaemon.ExecOutput> output;

    ExecCallback(Consumer<DockerDaemon.ExecOutput> output) {
        this.output = output;
    }

    @Override
    public void onNext(Frame frame) {
        if (stopped()) {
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
        DockerExecStream pipe =
                frame.getStreamType() == StreamType.STDERR ? DockerExecStream.STDERR : DockerExecStream.STDOUT;
        try {
            output.accept(new DockerDaemon.ExecOutput(pipe, text));
        } catch (RuntimeException e) {
            // The consumer failed (a dead session, a failed send). Stop the engine stream before the
            // exception travels up, or docker-java keeps reading into a socket nobody drains.
            breakWith(e);
            Failures.rethrow(e);
        }
    }
}
