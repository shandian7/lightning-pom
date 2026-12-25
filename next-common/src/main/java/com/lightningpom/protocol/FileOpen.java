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

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * The open of a file transfer: everything the receiving side needs to decide, before any byte moves,
 * whether this is a file it is willing to hold.
 *
 * <p>The size and digest are declared up front on purpose. The old LightningPom configured a two gigabyte ceiling
 * on its server against a five megabyte one on its agent, so a transfer could only ever fail partway —
 * which is not a rejection but a corrupt file. A peer that receives this frame can refuse it while the
 * answer still costs nothing.
 *
 * <p>{@code relativePath} is relative to {@code rootId}, an identifier the agent mapped to a directory when
 * it was configured. Absolute paths never appear on the wire, so there is nothing for an operator to typo
 * into a machine they do not administer.
 */
public record FileOpen(
        String transferId,
        FileDirection direction,
        String rootId,
        String relativePath,
        long sizeBytes,
        OpaqueBytes sha256,
        int chunkBytes,
        boolean replaceExisting,
        Instant expiresAt)
        implements TransferFrame {

    /**
     * The largest block that still fits a frame with room for its digest and index: base64 costs four
     * characters per three bytes, and the frame budget is counted in characters.
     */
    public static final int MAX_CHUNK_BYTES = 131_072;

    private static final String TRANSFER_ID_RULE = "[0-9a-fA-F-]{1,64}";

    public FileOpen {
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(sha256, "sha256");
        Objects.requireNonNull(expiresAt, "expiresAt");
        if (transferId == null || !transferId.matches(TRANSFER_ID_RULE)) {
            throw new IllegalArgumentException("transferId must be hex digits and dashes, not '" + transferId + "'");
        }
        if (rootId == null || rootId.isBlank()) {
            throw new IllegalArgumentException("rootId is required");
        }
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("relativePath is required");
        }
        if (relativePath.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("relativePath must not contain NUL");
        }
        if (sizeBytes <= 0) {
            throw new IllegalArgumentException("sizeBytes must be positive; an empty file is not a transfer");
        }
        if (chunkBytes <= 0 || chunkBytes > MAX_CHUNK_BYTES) {
            throw new IllegalArgumentException("chunkBytes must be between 1 and " + MAX_CHUNK_BYTES);
        }
        if (sha256.length() != 32) {
            throw new IllegalArgumentException("the file digest must be a SHA-256, got " + sha256.length() + " bytes");
        }
    }

    /**
     * Blocks this transfer will be cut into. Computed here rather than at each end so both sides count the
     * same way — an off-by-one at the tail is exactly the bug that produces a file one block short.
     */
    public int blockCount() {
        return Math.toIntExact((sizeBytes + chunkBytes - 1) / chunkBytes);
    }

    /**
     * Why the answer to this open could not be framed, or empty when it could.
     *
     * <p>An answer naming every block is the worst case, and the worst case is what a new file asks for, so
     * this is decided by the block count rather than by how many holes the peer happens to have. Both ends can
     * compute it before any byte moves: the sender because it chose the block size, the receiver because the
     * open declares it — and both say the same sentence, because a peer that ignores the answer does not get
     * to discover it later. An acknowledgement too wide for a frame is not refused by the protocol; the
     * servlet container closes the session over it, which reads as "the agent did not answer" on one side and
     * a reconnect on the other, and neither of those names a size.
     *
     * <p>The reason carries the arithmetic and the way out, because the only person who can act on it is
     * whoever set the block size for this deployment.
     */
    public Optional<String> acknowledgementTooWide() {
        int blocks = blockCount();
        if (blocks <= FileOpenAck.MAX_MISSING_BLOCKS) {
            return Optional.empty();
        }
        long least = (sizeBytes + FileOpenAck.MAX_MISSING_BLOCKS - 1) / FileOpenAck.MAX_MISSING_BLOCKS;
        return Optional.of(sizeBytes + " bytes in " + chunkBytes + "-byte blocks is " + blocks
                + " blocks, and an answer naming that many does not fit one frame ("
                + FileOpenAck.MAX_MISSING_BLOCKS + " is the limit). "
                + (least > MAX_CHUNK_BYTES
                        ? "No block size this protocol allows carries a file that large."
                        : "At least " + least + " bytes per block would."));
    }
}
