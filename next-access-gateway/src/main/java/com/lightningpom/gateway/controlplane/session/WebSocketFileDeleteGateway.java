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
import com.lightningpom.core.port.FileDeleteGateway;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.FileDeleteRequest;
import com.lightningpom.protocol.FileDeleteResult;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.TransferFrame;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Asks the agent that already holds the socket to remove one file, and waits for its verdict.
 *
 * <p>The request is routed through the session's reply queue rather than a map of futures, because the
 * deletion frames carry a transfer id for exactly the reason the transfer frames do: a machine that
 * answers after this call gave up is dropped instead of queued for nobody, and a session that ends while
 * the answer is in flight wakes the caller instead of leaving it parked.
 *
 * <p>A refusal keeps the agent's own code and reason. "The file was not there" and "the path leaves the
 * root" are different answers, and the machine holding the file is the only party that can tell them
 * apart.
 */
public class WebSocketFileDeleteGateway implements FileDeleteGateway {

    /** How long to wait for one verdict. A delete is one unlink; a minute is already a broken machine. */
    private static final Duration REPLY_TIMEOUT = Duration.ofSeconds(30);

    private final AgentSessionHandler sessions;

    public WebSocketFileDeleteGateway(AgentSessionHandler sessions) {
        this.sessions = sessions;
    }

    @Override
    public void delete(AgentRecord agent, FileDelete delete) {
        AgentSession session = sessions.sessionFor(agent.id())
                .filter(AgentSession::isAuthenticated)
                .orElseThrow(() -> new AgentUnreachableException("agent " + agent.name() + " has no live session"));

        if (!session.supportsFiles()) {
            throw new FileTransferRejectedException(
                    ErrorCode.NOT_SUPPORTED, "agent " + agent.name() + " did not advertise the files capability");
        }

        String transferId = UUID.randomUUID().toString();
        BlockingQueue<TransferFrame> replies = session.transfersFor(transferId);
        try {
            session.send(
                    MsgType.FILE_DELETE_REQUEST,
                    new FileDeleteRequest(transferId, delete.rootId(), delete.relativePath()));
            FileDeleteResult result = await(session, replies, transferId);
            if (!result.succeeded()) {
                throw new FileTransferRejectedException(
                        result.code(), "agent " + agent.name() + " refused to delete the file: " + result.detail());
            }
        } catch (UncheckedIOException | IllegalStateException gone) {
            throw new AgentUnreachableException("agent " + agent.name() + " closed during a delete", gone);
        } catch (InterruptedException stalled) {
            Thread.currentThread().interrupt();
            throw new AgentUnreachableException("interrupted while deleting a file on " + agent.name(), stalled);
        } finally {
            session.finishTransfer(transferId);
        }
    }

    /**
     * Waits for the one verdict, in ticks rather than one long park: a session that ends puts a marker in
     * the queue, and a marker nobody reads is a caller told "the machine is slow" about a machine that is
     * gone.
     */
    private FileDeleteResult await(AgentSession session, BlockingQueue<TransferFrame> replies, String transferId)
            throws InterruptedException {
        long deadline = System.nanoTime() + REPLY_TIMEOUT.toNanos();
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new FileTransferRejectedException(
                        ErrorCode.TIMEOUT,
                        "no answer for the deletion of " + transferId + " within " + REPLY_TIMEOUT.toMillis() + "ms");
            }
            TransferFrame reply =
                    replies.poll(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(200)), TimeUnit.NANOSECONDS);
            if (reply == null) {
                continue;
            }
            if (reply instanceof AgentSession.SessionGone) {
                throw new AgentUnreachableException("the session ended during a delete");
            }
            if (reply instanceof FileCancel cancelled) {
                throw new FileTransferRejectedException(ErrorCode.CANCELLED, cancelled.reason());
            }
            if (reply instanceof FileDeleteResult result) {
                return result;
            }
        }
    }
}
