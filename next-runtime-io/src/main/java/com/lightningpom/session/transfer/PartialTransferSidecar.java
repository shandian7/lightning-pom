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
package com.lightningpom.session.transfer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.BitSet;
import java.util.HexFormat;
import java.util.List;

/** Sidecar serialization, parsing and geometry validation for {@link PartialTransfer}. */
final class PartialTransferSidecar {

    private static final String STATE_VERSION = "lightningpom-partial-1";

    private PartialTransferSidecar() {}

    static void validate(String transferId, long sizeBytes, String fileSha256, int chunkBytes, Instant expiresAt) {
        if (transferId == null || !transferId.matches("[0-9a-fA-F-]{1,64}")) {
            throw new FileRejectedException("transfer id must be hex or a uuid, not '" + transferId + "'");
        }
        if (sizeBytes <= 0) {
            throw new FileRejectedException("a transfer must declare a positive size");
        }
        if (chunkBytes < PartialTransfer.MIN_CHUNK_BYTES) {
            throw new FileRejectedException("chunk size must be at least " + PartialTransfer.MIN_CHUNK_BYTES
                    + " bytes, got " + chunkBytes
                    + ": smaller blocks turn one file into a per-block acknowledgement and bitmap"
                    + " update, and the receiver refuses the geometry before the transfer starts");
        }
        if (fileSha256 == null || !fileSha256.matches("[0-9a-fA-F]{64}")) {
            throw new FileRejectedException("the file digest must be 64 hex characters");
        }
        if (expiresAt == null || expiresAt.isBefore(Instant.now().minusSeconds(1))) {
            throw new FileRejectedException("the transfer must expire in the future");
        }
    }

    static void write(Path sidecar, State state) throws IOException {
        String body = String.join(
                        "\n",
                        STATE_VERSION,
                        state.transferId(),
                        state.target(),
                        Long.toString(state.sizeBytes()),
                        state.fileSha256(),
                        Integer.toString(state.chunkBytes()),
                        Long.toString(state.expiresAt().getEpochSecond()),
                        Boolean.toString(state.replaceExisting()),
                        HexFormat.of().withUpperCase().formatHex(toBytes(state.received())))
                + "\n";
        Path tmp = sidecar.resolveSibling(sidecar.getFileName() + ".writing");
        Files.writeString(
                tmp,
                body,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        Files.move(tmp, sidecar, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static State read(Path sidecar) throws IOException {
        List<String> lines = Files.readAllLines(sidecar, StandardCharsets.UTF_8);
        if (lines.size() != 9 || !STATE_VERSION.equals(lines.getFirst())) {
            throw new IOException("sidecar " + sidecar + " is not a " + STATE_VERSION + " record");
        }
        return new State(
                lines.get(1),
                lines.get(2),
                Long.parseLong(lines.get(3)),
                lines.get(4),
                Integer.parseInt(lines.get(5)),
                Instant.ofEpochSecond(Long.parseLong(lines.get(6))),
                Boolean.parseBoolean(lines.get(7)),
                fromBytes(HexFormat.of().withUpperCase().parseHex(lines.get(8))));
    }

    private static byte[] toBytes(BitSet bits) {
        long[] words = bits.toLongArray();
        byte[] out = new byte[words.length * 8];
        for (int index = 0; index < words.length; index++) {
            for (int byteIndex = 0; byteIndex < 8; byteIndex++) {
                out[index * 8 + byteIndex] = (byte) (words[index] >>> (8 * byteIndex));
            }
        }
        return out;
    }

    private static BitSet fromBytes(byte[] value) {
        long[] words = new long[value.length / 8];
        for (int index = 0; index < words.length; index++) {
            long word = 0;
            for (int byteIndex = 0; byteIndex < 8; byteIndex++) {
                word |= (value[index * 8 + byteIndex] & 0xFFL) << (8 * byteIndex);
            }
            words[index] = word;
        }
        return BitSet.valueOf(words);
    }

    record State(
            String transferId,
            String target,
            long sizeBytes,
            String fileSha256,
            int chunkBytes,
            Instant expiresAt,
            boolean replaceExisting,
            BitSet received) {

        boolean matches(String otherId, Path otherTarget, long otherSize, String otherDigest, int otherChunks) {
            return transferId.equals(otherId)
                    && target.equals(otherTarget.toString())
                    && sizeBytes == otherSize
                    && fileSha256.equalsIgnoreCase(otherDigest)
                    && chunkBytes == otherChunks;
        }
    }
}
