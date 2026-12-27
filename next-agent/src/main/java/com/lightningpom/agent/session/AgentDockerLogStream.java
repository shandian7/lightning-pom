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
import com.lightningpom.protocol.DockerLogClose;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.DockerLogOpen;
import com.lightningpom.protocol.MsgType;
import java.util.function.BooleanSupplier;

/**
 * Runs one container log stream to its end off the socket thread. A cancel is answered with
 * {@link DockerLogCloseReason#CANCELLED}, not with a failure frame; a real engine failure while the stream was
 * live still travels as DOCKER_FAILED.
 */
final class AgentDockerLogStream {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.session");

    private AgentDockerLogStream() {}

    static void streamLogs(
            DockerDaemon docker,
            AgentFrameSender sender,
            BooleanSupplier closing,
            DockerLogOpen open,
            ActiveLogState stream,
            Runnable slotRelease) {
        if (closing.getAsBoolean() || stream.ended) {
            // The session ended between registration and this task starting. Opening the engine stream now would
            // spend a socket to feed nobody; the slot is already gone from activeLog.
            slotRelease.run();
            return;
        }
        try {
            docker.logs(
                    open.containerId(),
                    open.tail(),
                    open.follow(),
                    chunk -> emit(sender, closing, open.requestId(), stream, chunk.text()),
                    stream.cancelled::get);
            endLog(sender, closing, open.requestId(), stream);
        } catch (RuntimeException e) {
            if (stream.cancelled.get() || closing.getAsBoolean()) {
                endLog(sender, closing, open.requestId(), stream);
            } else if (!stream.sendFailed && !stream.ended) {
                sender.send(MsgType.DOCKER_FAILED, DockerFailureClassifier.failure(open.requestId(), e));
            }
        } finally {
            slotRelease.run();
        }
    }

    private static void emit(
            AgentFrameSender sender, BooleanSupplier closing, String requestId, ActiveLogState stream, String text) {
        LogChunkSplitter.emit(
                sender,
                MsgType.DOCKER_LOG_CHUNK,
                requestId,
                stream.sequence,
                text,
                () -> closing.getAsBoolean() || stream.ended || stream.cancelled.get(),
                () -> stream.sendFailed = true);
    }

    /** Sends the one frame that ends a stream, unless the session is gone or the send path already failed. */
    static void endLog(AgentFrameSender sender, BooleanSupplier closing, String requestId, ActiveLogState stream) {
        if (closing.getAsBoolean() || stream.sendFailed || stream.ended) {
            return;
        }
        try {
            sender.send(
                    MsgType.DOCKER_LOG_CLOSE,
                    new DockerLogClose(
                            requestId,
                            stream.cancelled.get() ? DockerLogCloseReason.CANCELLED : DockerLogCloseReason.COMPLETED));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.DEBUG, () -> "could not send the close of log stream " + requestId);
        }
    }
}
