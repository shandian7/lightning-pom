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
package com.lightningpom.asset.internal;

import com.lightningpom.asset.controlplane.transfer.TransferSpool;
import com.lightningpom.asset.core.usecase.PullFileUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.FilePullGateway.FilePull;
import com.lightningpom.core.port.FilePullGateway.Pulled;
import com.lightningpom.core.security.Principal;
import com.lightningpom.platform.controlplane.security.InternalCallers;
import java.nio.file.Path;
import java.time.Instant;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Taking one file off one machine, as another service asks for it.
 *
 * <p>The two entries are two different doors: {@code pull} addresses a managed machine, while
 * {@code pull-from-runner} addresses a runner row, which is not dispatchable and must not be asked for
 * anything but its read-only artifact tree.
 *
 * <p>Where the file lands is this service's decision. The destination is derived from the transfer id, so
 * the ground a caller can name is the ground this service published and nothing else; the answer carries
 * the path back, and the caller reads the bytes from the spool.
 */
@RestController
@RequestMapping("/internal/pull-file-use-case")
public class PullFileInternalController {

    private final PullFileUseCase pulls;
    private final TransferSpool spool;

    public PullFileInternalController(PullFileUseCase pulls, TransferSpool spool) {
        this.pulls = pulls;
        this.spool = spool;
    }

    /** Pulls one file off a managed machine. */
    @PostMapping("/pull")
    public InternalApi.PulledSummary pull(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.PullFileRequest request) {
        return drive(headers, request, false);
    }

    /** Pulls one file off a runner's read-only artifact tree. */
    @PostMapping("/pull-from-runner")
    public InternalApi.PulledSummary pullFromRunner(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.PullFileRequest request) {
        return drive(headers, request, true);
    }

    private InternalApi.PulledSummary drive(HttpHeaders headers, InternalApi.PullFileRequest request, boolean runner) {
        Principal caller = InternalCallers.principal(headers);
        TenantId tenant = TenantId.parse(request.tenantId());
        AgentId agent = AgentId.parse(request.agentId());
        Path destination = spool.allocateDownload(request.transferId());
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        FilePull pull = new FilePull(request.transferId(), request.rootId(), request.relativePath(), destination);
        Pulled pulled = InternalCallers.authorized(
                caller,
                () -> runner
                        ? pulls.pullFromRunner(caller, tenant, agent, pull, now)
                        : pulls.pull(caller, tenant, agent, pull, now));
        return new InternalApi.PulledSummary(pulled.destination(), pulled.sizeBytes(), pulled.sha256());
    }
}
