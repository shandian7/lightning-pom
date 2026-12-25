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
package com.lightningpom.pipeline.client;

import com.lightningpom.client.RemoteCall;
import java.nio.file.Path;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The transfer spool, over HTTP from the asset-operations service.
 *
 * <p>The spool's ground moved to that service with the split: the bytes a release reads and the bytes it
 * hands back now live on the other side of the boundary. The allocation therefore asks the owning service
 * for the slot and answers with the path it published, and the release reads that path on the ground the
 * owning service named.
 */
public final class UnwiredTransferSpool implements TransferSpool {

    /** The service that owns the spool. */
    private static final String SERVICE = "asset-operations";

    /** The door that publishes one slot. */
    private static final String ALLOCATE = "/internal/transfer-spool/allocate-download";

    /** The door that takes a slot back. */
    private static final String DISCARD = "/internal/transfer-spool/discard";

    private final RestClient http;

    public UnwiredTransferSpool(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Path allocateDownload(String transferId) {
        Download allocated = RemoteCall.call(
                SERVICE,
                "TransferSpool.allocateDownload",
                () -> http.post()
                        .uri(ALLOCATE)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new AllocateRequest(transferId))
                        .retrieve()
                        .body(Download.class));
        if (allocated == null || allocated.path() == null) {
            throw new IllegalStateException(SERVICE + " answered TransferSpool.allocateDownload with no slot");
        }
        return Path.of(allocated.path());
    }

    @Override
    public void discard(Path file) {
        RemoteCall.call(
                SERVICE,
                "TransferSpool.discard",
                () -> http.post()
                        .uri(DISCARD)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new DiscardRequest(file.toString()))
                        .retrieve()
                        .toBodilessEntity());
    }

    /** The allocation's request: the transfer the slot belongs to. */
    public record AllocateRequest(String transferId) {}

    /** The allocation's answer: the path the slot was published at. */
    public record Download(String path) {}

    /** The discard's request: the slot that has been read. */
    public record DiscardRequest(String path) {}

    @Override
    public String toString() {
        return "TransferSpool[" + SERVICE + "]";
    }
}
