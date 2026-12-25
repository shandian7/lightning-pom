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
package com.lightningpom.protocol;

import java.util.Objects;

/**
 * The agent's answer to a {@link FilePullRequest}: the file exists, it may have it, and here is what the
 * blocks will be.
 *
 * <p>Size and whole-file digest originate here rather than in the request, because the agent is the one that
 * has to read the file to know either. A requester cannot verify what it was never told.
 *
 * <p>{@code chunkBytes} is the block size the agent will actually send, and it may legitimately be smaller
 * than requested. Unlike the push direction — where the receiver had already built its partial with the
 * proposed size, so a second number could only ever repeat the first — here the sender picks the size before
 * any block exists, so the requester has to be told which arithmetic the offsets follow.
 */
public record FilePullAvailable(String transferId, long sizeBytes, OpaqueBytes sha256, int chunkBytes)
        implements TransferFrame {

    public FilePullAvailable {
        Objects.requireNonNull(transferId, "transferId");
        Objects.requireNonNull(sha256, "sha256");
        if (sizeBytes <= 0) {
            throw new IllegalArgumentException("sizeBytes must be positive; an empty file is not a transfer");
        }
        if (chunkBytes <= 0 || chunkBytes > FileOpen.MAX_CHUNK_BYTES) {
            throw new IllegalArgumentException("chunkBytes must be between 1 and " + FileOpen.MAX_CHUNK_BYTES);
        }
        if (sha256.length() != 32) {
            throw new IllegalArgumentException("the file digest must be a SHA-256, got " + sha256.length() + " bytes");
        }
    }

    public int blockCount() {
        return Math.toIntExact((sizeBytes + chunkBytes - 1) / chunkBytes);
    }
}
