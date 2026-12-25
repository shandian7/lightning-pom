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
package com.lightningpom.pipeline.core.port;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.UUID;

/**
 * Puts one file on one managed machine, through the service that owns transfers.
 *
 * <p>Release rollback restores a release's old content onto machines, which is a file transfer: it needs the
 * transfer ledger, the two audit events and the "is there room" answer, all of which belong to asset-operations.
 * This process cannot run {@code PushFileUseCase} itself - its {@code FilePushGateway} lives where the agent
 * sockets live, and building a second ledger here would put the same transfer in two tables.
 *
 * <p>So the operation crosses the internal door instead, and the caller travels with it: the endpoint answers
 * for the operator who asked for the rollback, not for the pipeline service.
 */
public interface ReleaseFilePusher {

    /**
     * Pushes {@code content} to one agent under one release's own transfer.
     *
     * @param transferId the id this rollback already named; the owner records it in its ledger
     * @param rootId the agent-configured root the path is relative to, as the roster spelled it
     * @param sizeBytes the measured size of {@code content}, stated rather than re-measured by the wire
     * @param sha256Hex the content's digest, so the receiving side can prove what arrived
     */
    void push(
            Principal caller,
            TenantId tenant,
            AgentId agent,
            UUID transferId,
            String rootId,
            String relativePath,
            long sizeBytes,
            String sha256Hex,
            boolean replaceExisting,
            Instant now,
            byte[] content);
}
