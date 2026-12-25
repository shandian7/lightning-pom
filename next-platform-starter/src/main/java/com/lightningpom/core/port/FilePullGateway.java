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
 * How the control plane takes a file off a managed machine.
 *
 * <p>The mirror of {@link FilePushGateway}, and the reason the receiving spool lives in a module both sides
 * can reach: in a pull the control plane is the one that has to refuse a block whose digest does not match,
 * and refuse to publish a file that does not. Writing that rule a second time here would give the two
 * directions two different ideas about when a file is trustworthy — which is how the old project ended up
 * with several upload paths that each failed in their own way.
 */
public interface FilePullGateway {

    /**
     * Reads one file out of the agent and publishes it at {@link FilePull#destination()}.
     *
     * @return the size and digest the agent declared, which are the only true statement about what arrived
     * @throws AgentUnreachableException when the agent has no live session, or stopped answering
     * @throws FileTransferRejectedException when the agent refused, or the bytes did not add up
     */
    Pulled pull(AgentRecord agent, FilePull pull);

    /**
     * What to fetch and where to put it. {@code destination} must be in a directory that already exists:
     * publishing is a rename, and a rename into a missing directory is an error rather than a surprise.
     */
    record FilePull(String transferId, String rootId, String relativePath, Path destination) {

        public FilePull {
            Objects.requireNonNull(destination, "destination");
            TransferText.require("transferId", transferId);
            TransferText.require("rootId", rootId);
            TransferText.require("relativePath", relativePath);
            if (destination.getFileName() == null) {
                throw new IllegalArgumentException("destination must name a file, not a directory");
            }
        }
    }

    /**
     * A published file and what it is. The caller reads the content from {@code destination}, so the size
     * and digest travel with it: whoever serves the result to a person must not have to hash it again to
     * know what it was, and a file whose digest is unknown is a file nobody can vouch for afterwards.
     */
    record Pulled(Path destination, long sizeBytes, OpaqueBytes sha256) {

        public Pulled {
            Objects.requireNonNull(destination, "destination");
            Objects.requireNonNull(sha256, "sha256");
        }
    }
}
