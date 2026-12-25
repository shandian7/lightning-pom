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

import com.lightningpom.asset.core.usecase.CancelTransferUseCase;
import com.lightningpom.asset.core.usecase.ListTransfersUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.security.Principal;
import com.lightningpom.platform.controlplane.controller.ViewTimes;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * What is moving, and what moved recently, on one machine.
 *
 * <p>The read half of the ledger. It answers "is that upload still going" without walking the audit chain,
 * and it is the screen an operator stands in front of when deciding whether to cancel something — which is
 * why the rows it shows have to be closed honestly (see {@code PushFileUseCase}'s failure path).
 */
@RestController
@RequestMapping(path = "/api/v1/agents/{agentId}/transfers", produces = MediaType.APPLICATION_JSON_VALUE)
public class TransferController {

    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = ListTransfersUseCase.MAX_PAGE;

    private final ListTransfersUseCase listTransfers;
    private final CancelTransferUseCase cancelTransfer;

    private final Clock clock;

    public TransferController(ListTransfersUseCase listTransfers, CancelTransferUseCase cancelTransfer, Clock clock) {
        this.listTransfers = listTransfers;
        this.cancelTransfer = cancelTransfer;
        this.clock = clock;
    }

    /**
     * Newest first, capped. The path is reported as the digest the ledger holds rather than as the path: the
     * readable route is in the audit record, which {@code transferId} points at.
     */
    @GetMapping
    public PageResult<TransferView> list(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return listTransfers
                .page(caller, caller.tenant(), AgentId.parse(agentId), PageRequest.of(current, size))
                .map(TransferView::of);
    }

    /**
     * Gives up on one transfer: the peer is told to stop and to delete the partial it holds, and the request
     * thread driving it here is woken.
     *
     * <p>202 rather than 200, because that is all this can honestly claim. The transfer's own terminal record
     * — {@code file.push.finish} with {@code code=CANCELLED}, and the ledger row closing as cancelled — is
     * written by the thread that was driving it, a moment after this answers. A 200 would be reporting the
     * unwind as already done.
     */
    @DeleteMapping("/{transferId}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public CancelView cancel(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String transferId,
            @RequestParam(name = "reason", defaultValue = "") String reason) {
        TransferLedger.Transfer row = cancelTransfer.cancel(
                caller, caller.tenant(), AgentId.parse(agentId), transferId, reason, clock.instant());
        return new CancelView(
                row.transferId(),
                "cancelling",
                "the peer has been told to stop and forget;"
                        + " the transfer's own terminal event is written by the thread driving it");
    }

    public record CancelView(String transferId, String outcome, String detail) {}

    /**
     * Both stamps travel, because they answer different questions and an operator reading one row is entitled
     * to tell them apart: {@code updatedAt} is when anybody last touched the row — including when a cancel was
     * filed — and {@code progressAt} is when the driver last said bytes arrived at the peer, which is the one
     * that says whether this transfer is actually moving.
     */
    public record TransferView(
            String transferId,
            String direction,
            String state,
            String pathDigest,
            long sizeBytes,
            long bytesTransferred,
            String sha256,
            long openedAtEpochMillis,
            long updatedAtEpochMillis,
            Long progressAtEpochMillis,
            String detail) {

        static TransferView of(TransferLedger.Transfer row) {
            return new TransferView(
                    row.transferId(),
                    row.direction().name(),
                    row.state().name(),
                    row.pathDigest(),
                    row.sizeBytes(),
                    row.bytesTransferred(),
                    row.sha256(),
                    row.openedAt().toEpochMilli(),
                    row.updatedAt().toEpochMilli(),
                    ViewTimes.epochMilli(row.progressAt()),
                    row.detail());
        }
    }
}
