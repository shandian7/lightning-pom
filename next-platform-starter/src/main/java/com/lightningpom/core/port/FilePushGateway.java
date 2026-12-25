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
package com.lightningpom.core.port;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.protocol.OpaqueBytes;
import java.nio.file.Path;
import java.util.Objects;

/**
 * How the control plane writes a file onto a managed machine.
 *
 * <p>Outbound only, like {@link CommandGateway}: the agent holds the connection, so nothing has to be opened
 * on a customer network.
 *
 * <p>The content is a path on the control plane, not a stream. A push declares its size and whole-file
 * digest <em>before</em> the first byte moves, and neither of those is knowable from a stream nobody has
 * read — so whatever hands content to this port (an uploaded file, a build artifact) spools it first. That
 * is also what makes a retry possible at all: a stream can only be read once.
 */
public interface FilePushGateway {

    /**
     * @return what was actually sent, so the caller can record it without hashing the file a second time
     * @throws AgentUnreachableException when the agent has no live session, or the link died mid-transfer
     * @throws FileTransferRejectedException when the agent refused, and nothing was published
     */
    Pushed push(AgentRecord agent, FilePush push);

    /**
     * One file, one destination. {@code relativePath} is relative to a root the agent itself configured;
     * an absolute path never reaches this type, because the agent would have to refuse it anyway.
     *
     * <p>{@code transferId} is supplied by the caller for the same reason {@code CommandExecutionSpec} carries
     * its own: the caller has to be able to refer to the transfer — in the audit chain, in a response —
     * before the bytes have moved.
     *
     * <p>{@code sizeBytes} and {@code sha256} travel with the request for the same reason and from the same
     * place: whoever spooled the bytes measured them once, and both the ledger row and the audit's start
     * event have to name them <em>before</em> the transfer exists. The sender verifies the file still matches
     * the declaration; it does not go and hash it again, which would mean two answers to "what is this file"
     * with a window between them.
     */
    record FilePush(
            String transferId,
            Path source,
            String rootId,
            String relativePath,
            long sizeBytes,
            OpaqueBytes sha256,
            boolean replaceExisting) {

        public FilePush {
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(sha256, "sha256");
            TransferText.require("transferId", transferId);
            TransferText.require("rootId", rootId);
            TransferText.require("relativePath", relativePath);
            if (sizeBytes <= 0) {
                throw new IllegalArgumentException("there is nothing to push in a file of " + sizeBytes + " bytes");
            }
            if (sha256.length() != 32) {
                throw new IllegalArgumentException("a SHA-256 is 32 bytes, got " + sha256.length());
            }
        }
    }

    /**
     * The size and digest the agent was told to expect and then verified. Both are measured from the source
     * file by the sender, which is the only party that has the bytes and the whole file at the same time.
     */
    record Pushed(String transferId, long sizeBytes, OpaqueBytes sha256) {

        public Pushed {
            Objects.requireNonNull(transferId, "transferId");
            Objects.requireNonNull(sha256, "sha256");
        }
    }
}
