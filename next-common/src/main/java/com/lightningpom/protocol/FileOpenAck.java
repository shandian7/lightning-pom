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

import java.util.List;
import java.util.Objects;

/**
 * The receiving side's answer to a {@link FileOpen}: which blocks it still needs.
 *
 * <p>There is deliberately no accepted chunk size here. The receiver creates the partial file with the size
 * the open declared, so an answer that could name a different one would describe a file it is not holding —
 * the resume would then be computed against one chunking and written with another. If a receiver ever needs
 * to cap block size, that belongs in the refusal, not in a second number for the same fact.
 *
 * <p>{@code missingBlocks} is what makes resume real. It is a list of indices rather than a bitmap because
 * the frame budget counts characters and an empty list is the common case — and because it is a list, the
 * frame it travels in grows with the file and shrinks with the block size, which is a ceiling on both.
 * {@link #MAX_MISSING_BLOCKS} is that ceiling, measured rather than derived; an acknowledgement that would
 * need more than it cannot be sent at all, so an open that would demand one is refused while the answer
 * still costs nothing.
 */
public record FileOpenAck(String transferId, List<Integer> missingBlocks) implements TransferFrame {

    /**
     * The largest fully-missing block list that still fits one frame, taken with a margin below the crossing
     * measured against the real encoder: a frame with an empty list is 159 characters once the sequence
     * number is as wide as it can ever be, a list of {@code n} indices costs two brackets, the digits of
     * every index and {@code n - 1} commas, and the cap is {@code 262 144} characters. The first list that
     * does not fit names 45 517 blocks; at this limit the widest answer the protocol allows is 259 048
     * characters, which leaves 3 096 of the frame unused rather than 3.
     *
     * <p>What it means for a transfer, at the block sizes this deployment is allowed to negotiate
     * (1 to {@link FileOpen#MAX_CHUNK_BYTES}): 45 000 blocks is about 5.5 GiB of file at the default 128 KiB
     * chunks, about 176 MiB at 4 KiB chunks and about 44 MiB at 1 KiB. The block size is set once for the
     * deployment, so the ceiling it implies is a fact about the deployment, not about the file — which is why
     * it has to be said out loud rather than discovered by a session dying mid-transfer.
     */
    public static final int MAX_MISSING_BLOCKS = 45_000;

    private static final String TRANSFER_ID_RULE = "[0-9a-fA-F-]{1,64}";

    public FileOpenAck {
        missingBlocks = missingBlocks == null ? List.of() : List.copyOf(missingBlocks);
        Objects.requireNonNull(transferId, "transferId");
        if (!transferId.matches(TRANSFER_ID_RULE)) {
            throw new IllegalArgumentException("transferId must be hex digits and dashes, not '" + transferId + "'");
        }
        for (Integer index : missingBlocks) {
            if (index == null || index < 0) {
                throw new IllegalArgumentException("missing block indices must be non-negative");
            }
        }
        if (missingBlocks.size() > MAX_MISSING_BLOCKS) {
            throw new IllegalArgumentException("an acknowledgement naming " + missingBlocks.size()
                    + " blocks does not fit a frame; " + MAX_MISSING_BLOCKS + " is the limit");
        }
    }
}
