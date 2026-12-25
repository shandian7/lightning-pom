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

import com.lightningpom.asset.controlplane.application.FileStreamService;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.FilePushGateway.Pushed;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.platform.controlplane.security.InternalCallers;
import com.lightningpom.protocol.ErrorCode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.Base64;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The release rollback's file push, answered here because transfers are this service's.
 *
 * <p>Rollback restores a release's old content onto machines. That is a transfer like any other, so it gets the
 * ledger rows, the two audit events and the "is there room" answer - all of which live here. The pipeline
 * service that drives the rollback names the caller in the headers; this side authorizes as that operator and
 * records the work under them, exactly as the operator-facing upload does.
 */
@RestController
@RequestMapping("/internal/asset-release")
public class ReleaseTransferInternalController {

    private final FileStreamService files;

    public ReleaseTransferInternalController(FileStreamService files) {
        this.files = files;
    }

    @PostMapping("/push")
    public PushedView push(@RequestHeader HttpHeaders headers, @RequestBody PushRequest request) {
        Principal caller = InternalCallers.principal(headers);
        return InternalCallers.authorized(caller, () -> {
            byte[] content = Base64.getDecoder().decode(request.contentBase64());
            try (var in = new ByteArrayInputStream(content)) {
                Pushed pushed = files.push(
                        caller,
                        TenantId.parse(request.tenant()),
                        new AgentId(InternalCallers.uuid(request.agentId(), "agent id")),
                        request.transferId(),
                        request.rootId(),
                        request.relativePath(),
                        request.replaceExisting(),
                        in,
                        Instant.parse(request.now()));
                // The spool re-measures; the rollback named what it was restoring, and a transfer that lands as
                // something else is refused rather than written into a release's history.
                if (pushed.sizeBytes() != request.sizeBytes()
                        || !pushed.sha256().toHex().equalsIgnoreCase(request.sha256Hex())) {
                    throw new FileTransferRejectedException(
                            ErrorCode.CONFLICT,
                            "the pushed bytes are not the ones this rollback named: stated "
                                    + request.sizeBytes() + " bytes " + request.sha256Hex() + ", arrived "
                                    + pushed.sizeBytes() + " bytes "
                                    + pushed.sha256().toHex());
                }
                return new PushedView(
                        pushed.transferId(), pushed.sizeBytes(), pushed.sha256().toHex());
            } catch (IOException refused) {
                throw new IllegalStateException("the release backup could not be streamed", refused);
            }
        });
    }

    /** Which machine and path, the id this rollback already named, the bytes, and the size and digest the caller
     * measured - the receiving side re-measures and refuses a mismatch rather than trusting the statement. */
    public record PushRequest(
            String tenant,
            String agentId,
            String transferId,
            String rootId,
            String relativePath,
            long sizeBytes,
            String sha256Hex,
            boolean replaceExisting,
            String contentBase64,
            String now) {}

    public record PushedView(String transferId, long sizeBytes, String sha256Hex) {}
}
