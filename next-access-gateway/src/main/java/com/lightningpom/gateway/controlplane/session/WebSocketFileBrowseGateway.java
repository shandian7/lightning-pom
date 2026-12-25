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
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.protocol.FileEntry;
import com.lightningpom.protocol.FileManageRequest;
import com.lightningpom.protocol.FileManageResult;
import com.lightningpom.protocol.MsgType;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Sends read-only file requests to a live agent and waits for its bounded answer.
 *
 * <p>Ten seconds is the platform's own deadline; a listing is a directory read, not a transfer. A closed
 * socket or a missed deadline is {@link AgentUnreachableException}, while an agent's explicit refusal is a
 * {@link FileTransferRejectedException} that carries the code and the sentence the operator should see.
 */
public class WebSocketFileBrowseGateway implements FileBrowseGateway {

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);

    private final AgentSessionHandler sessions;
    private final Duration timeout;

    public WebSocketFileBrowseGateway(AgentSessionHandler sessions) {
        this(sessions, DEFAULT_TIMEOUT);
    }

    WebSocketFileBrowseGateway(AgentSessionHandler sessions, Duration timeout) {
        this.sessions = sessions;
        this.timeout = timeout;
    }

    @Override
    public List<FileEntry> roots(AgentRecord agent) {
        return answer(agent, FileManageRequest.roots(UUID.randomUUID().toString()))
                .entries();
    }

    @Override
    public Listing list(AgentRecord agent, String rootId, String path, int limit) {
        FileManageResult result =
                answer(agent, FileManageRequest.list(UUID.randomUUID().toString(), rootId, path, limit));
        return new Listing(result.entries(), result.truncated());
    }

    @Override
    public Text readText(AgentRecord agent, String rootId, String path, long offset, int limit) {
        FileManageResult result =
                answer(agent, FileManageRequest.readText(UUID.randomUUID().toString(), rootId, path, offset, limit));
        return new Text(result.text(), result.sizeBytes(), result.truncated(), result.binary());
    }

    private FileManageResult answer(AgentRecord agent, FileManageRequest request) {
        AgentSession session = sessions.sessionFor(agent.id())
                .filter(AgentSession::isAuthenticated)
                .filter(AgentSession::supportsFiles)
                .orElseThrow(
                        () -> new AgentUnreachableException("agent " + agent.name() + " holds no live files session"));
        CompletableFuture<FileManageResult> future = session.stageFileManage(request.requestId());
        try {
            session.send(MsgType.FILE_MANAGE_REQUEST, request);
        } catch (UncheckedIOException | IllegalStateException gone) {
            session.abandonFileManage(request.requestId());
            throw new AgentUnreachableException("agent " + agent.name() + " closed mid-request", gone);
        }
        FileManageResult result;
        try {
            result = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException slow) {
            session.abandonFileManage(request.requestId());
            throw new AgentUnreachableException(
                    "agent " + agent.name() + " did not answer the file browse within " + timeout.toMillis() + "ms",
                    slow);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            session.abandonFileManage(request.requestId());
            throw new AgentUnreachableException("interrupted while waiting for agent " + agent.name(), interrupted);
        } catch (ExecutionException failed) {
            session.abandonFileManage(request.requestId());
            if (failed.getCause() instanceof AgentUnreachableException gone) {
                throw gone;
            }
            throw new AgentUnreachableException("agent " + agent.name() + " failed the file browse", failed.getCause());
        }
        if (!result.accepted()) {
            throw new FileTransferRejectedException(result.code(), result.reason());
        }
        return result;
    }
}
