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
package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.OpenDockerLogsUseCase;
import com.lightningpom.core.usecase.OpenSwarmLogsUseCase;
import com.lightningpom.protocol.SwarmLogTarget;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;

/**
 * The NDJSON log-stream response shared by the Docker container and the Swarm service/task routes.
 *
 * <p>The use case is opened on the request thread so a bad tail, a caller without {@code READ_DOCKER}, or a
 * machine that cannot serve the engine is refused with a status before a byte of the body is committed. Once
 * the stream has started, a failure is an event ({@code {"failed":"TIMED_OUT"}}), not a new HTTP status: the
 * status line has already gone out. The emitter has no async timeout because a quiet workload is healthy;
 * {@link DockerLogStreamPump} ends the stream for a slow reader and closes the handle on every exit path.
 */
final class DockerLogResponses {

    private DockerLogResponses() {}

    static ResponseBodyEmitter container(
            OpenDockerLogsUseCase logs,
            Principal caller,
            String agentId,
            String containerId,
            int tail,
            boolean follow,
            HttpServletResponse response) {
        DockerLogStreamPump pump = new DockerLogStreamPump();
        var opened = logs.open(caller, caller.tenant(), AgentId.parse(agentId), containerId, tail, follow, pump);
        pump.attach(opened);
        return emit(pump, response);
    }

    static ResponseBodyEmitter swarm(
            OpenSwarmLogsUseCase logs,
            Principal caller,
            String agentId,
            SwarmLogTarget target,
            String targetId,
            int tail,
            boolean follow,
            HttpServletResponse response) {
        DockerLogStreamPump pump = new DockerLogStreamPump();
        var opened = logs.open(caller, caller.tenant(), AgentId.parse(agentId), target, targetId, tail, follow, pump);
        pump.attach(opened);
        return emit(pump, response);
    }

    /** Headers are set before the drain thread exists; metadata set after that would race the first byte. */
    private static ResponseBodyEmitter emit(DockerLogStreamPump pump, HttpServletResponse response) {
        response.setContentType(DockerController.LOGS_MEDIA_TYPE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(HttpHeaders.PRAGMA, "no-cache");
        ResponseBodyEmitter emitter = new ResponseBodyEmitter(-1L);
        emitter.onCompletion(pump::cancel);
        emitter.onError(failure -> pump.cancel());
        emitter.onTimeout(pump::cancel);
        pump.start(new DockerLogStreamPump.Sink() {
            @Override
            public void write(byte[] line) throws IOException {
                emitter.send(line);
            }

            @Override
            public void complete() {
                emitter.complete();
            }

            @Override
            public void failed(Throwable cause) {
                emitter.completeWithError(cause);
            }
        });
        return emitter;
    }
}
