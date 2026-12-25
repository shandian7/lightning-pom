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

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.FileWriteGateway;
import com.lightningpom.protocol.FileWriteRequest;
import com.lightningpom.protocol.FileWriteResult;
import com.lightningpom.protocol.MsgType;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Sends one write action and waits for its bounded answer; ten seconds is the platform's deadline. */
public class WebSocketFileWriteGateway implements FileWriteGateway {

    private final AgentSessionHandler sessions;
    private final Duration timeout;

    public WebSocketFileWriteGateway(AgentSessionHandler sessions) {
        this(sessions, Duration.ofSeconds(10));
    }

    WebSocketFileWriteGateway(AgentSessionHandler sessions, Duration timeout) {
        this.sessions = sessions;
        this.timeout = timeout;
    }

    @Override
    public String writeText(AgentRecord agent, String rootId, String path, String content) {
        return answer(agent, FileWriteRequest.writeText(UUID.randomUUID().toString(), rootId, path, content))
                .backupPath();
    }

    @Override
    public void mkdir(AgentRecord agent, String rootId, String path) {
        answer(agent, FileWriteRequest.mkdir(UUID.randomUUID().toString(), rootId, path));
    }

    @Override
    public void rename(AgentRecord agent, String rootId, String path, String targetPath) {
        answer(agent, FileWriteRequest.rename(UUID.randomUUID().toString(), rootId, path, targetPath));
    }

    @Override
    public void delete(AgentRecord agent, String rootId, String path) {
        answer(agent, FileWriteRequest.delete(UUID.randomUUID().toString(), rootId, path));
    }

    @Override
    public void chmod(AgentRecord agent, String rootId, String path, String mode) {
        answer(agent, FileWriteRequest.chmod(UUID.randomUUID().toString(), rootId, path, mode));
    }

    private FileWriteResult answer(AgentRecord agent, FileWriteRequest request) {
        AgentSession session = sessions.sessionFor(agent.id())
                .filter(AgentSession::isAuthenticated)
                .filter(AgentSession::supportsFiles)
                .orElseThrow(
                        () -> new AgentUnreachableException("agent " + agent.name() + " holds no live files session"));
        CompletableFuture<FileWriteResult> future = session.stageFileWrite(request.requestId());
        try {
            session.send(MsgType.FILE_WRITE_REQUEST, request);
        } catch (UncheckedIOException | IllegalStateException gone) {
            session.abandonFileWrite(request.requestId());
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-write", gone);
        }
        try {
            FileWriteResult result = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!result.accepted()) {
                throw new FileTransferRejectedException(result.code(), result.reason());
            }
            return result;
        } catch (TimeoutException slow) {
            session.abandonFileWrite(request.requestId());
            throw new AgentUnreachableException("agent " + agent.name() + " did not answer the write", slow);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            session.abandonFileWrite(request.requestId());
            throw new AgentUnreachableException("interrupted while waiting for agent " + agent.name(), interrupted);
        } catch (ExecutionException failed) {
            session.abandonFileWrite(request.requestId());
            if (failed.getCause() instanceof AgentUnreachableException gone) {
                throw gone;
            }
            throw new AgentUnreachableException("agent " + agent.name() + " failed the write", failed.getCause());
        }
    }
}
