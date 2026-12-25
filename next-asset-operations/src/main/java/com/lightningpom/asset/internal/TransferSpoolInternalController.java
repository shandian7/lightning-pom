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
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.platform.controlplane.security.InternalCallers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The control plane's own ground for files that are crossing it, as another service uses it.
 *
 * <p>A slot is named by the transfer that will use it, and the path is derived from that name rather than
 * taken from the wire: a caller that could name any path would be able to read anything this service keeps
 * on its disk. The file's name is the transfer id, so a caller that kept the transfer id can find the slot
 * again.
 */
@RestController
@RequestMapping("/internal/transfer-spool")
public class TransferSpoolInternalController {

    private final TransferSpool spool;

    public TransferSpoolInternalController(TransferSpool spool) {
        this.spool = spool;
    }

    /** Where one transfer's file is published before it is read. */
    @PostMapping("/allocate-download")
    public InternalApi.SpoolSlot allocateDownload(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.TransferRequest request) {
        Principal caller = InternalCallers.principal(headers);
        return InternalCallers.authorized(caller, () -> {
            RoleBasedAuthorizer.require(caller, Action.PULL_FILE, caller.tenant());
            return new InternalApi.SpoolSlot(
                    spool.allocateDownload(request.transferId()).toString());
        });
    }

    /** The published file's bytes: the caller reads them and writes them into its own ground. */
    @PostMapping("/read")
    public byte[] read(@RequestHeader HttpHeaders headers, @RequestBody InternalApi.TransferRequest request) {
        Principal caller = InternalCallers.principal(headers);
        return InternalCallers.authorized(caller, () -> {
            RoleBasedAuthorizer.require(caller, Action.PULL_FILE, caller.tenant());
            return bytes(spool.allocateDownload(request.transferId()));
        });
    }

    /** Takes back one file that has been read. */
    @PostMapping("/discard")
    public void discard(@RequestHeader HttpHeaders headers, @RequestBody InternalApi.TransferRequest request) {
        Principal caller = InternalCallers.principal(headers);
        InternalCallers.authorized(caller, () -> {
            RoleBasedAuthorizer.require(caller, Action.PULL_FILE, caller.tenant());
            spool.discard(spool.allocateDownload(request.transferId()));
            return null;
        });
    }

    private static byte[] bytes(Path published) {
        try {
            return Files.readAllBytes(published);
        } catch (IOException absent) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no published file at " + published.getFileName());
        }
    }
}
