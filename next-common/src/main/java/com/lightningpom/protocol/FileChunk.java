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

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;

/**
 * One block of file content, addressed by index.
 *
 * <p>The index is the identity of the block, not its order of arrival: a retransmit writes the same offset,
 * out-of-order arrival is fine, and the receiver can answer "which do you still need" without remembering
 * what it was sent. The per-block digest is what makes that safe — the old protocol checked a single
 * checksum at the end of a merge, so a wrong block was only ever discoverable as a failed whole.
 */
public record FileChunk(String transferId, int index, OpaqueBytes sha256, Base64Bytes data) implements TransferFrame {

    public FileChunk {
        Objects.requireNonNull(transferId, "transferId");
        Objects.requireNonNull(sha256, "sha256");
        Objects.requireNonNull(data, "data");
        if (index < 0) {
            throw new IllegalArgumentException("block index must not be negative");
        }
        if (sha256.length() != 32) {
            throw new IllegalArgumentException("the block digest must be a SHA-256, got " + sha256.length() + " bytes");
        }
        if (data.length() == 0) {
            throw new IllegalArgumentException("an empty block says nothing; send no block instead");
        }
    }

    /**
     * The digest a block must carry: SHA-256 over exactly those bytes, as the one definition both ends use.
     */
    public static OpaqueBytes digestOf(byte[] block) {
        try {
            return OpaqueBytes.of(MessageDigest.getInstance("SHA-256").digest(block));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable on this JVM", e);
        }
    }

    /**
     * True when {@code block} is the content this chunk claims to carry. Checked before writing, because a
     * block that landed at the wrong index would otherwise be published as a file matching no digest anyone
     * agreed to.
     */
    public boolean digestMatches(byte[] block) {
        return sha256.matchesConstantTime(digestOf(block));
    }
}
