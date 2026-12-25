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
package com.lightningpom.agent.file;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.session.transfer.ContentDigest;
import com.lightningpom.session.transfer.FileRejectedException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Reading a file out in blocks: bounded memory per call, and no truncated block slipping through.
 */
class PullSourceTest {

    private static final int CHUNK = 8;
    private static final byte[] CONTENT = "0123456789abcdef0123456789ab".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path dir;

    @Test
    void blocksReassembleToTheFileAndTheTailIsShorter() throws IOException {
        Path file = write("payload.bin", CONTENT);

        try (PullSource source = PullSource.open(file, CHUNK)) {
            assertEquals(CONTENT.length, source.sizeBytes());
            assertEquals(4, source.blockCount());

            byte[] rebuilt = new byte[CONTENT.length];
            int offset = 0;
            for (int index = 0; index < source.blockCount(); index++) {
                byte[] block = source.readBlock(index);
                assertEquals(
                        index == source.blockCount() - 1 ? 4 : CHUNK,
                        block.length,
                        "no block may exceed the negotiated chunk");
                System.arraycopy(block, 0, rebuilt, offset, block.length);
                offset += block.length;
            }
            assertArrayEquals(CONTENT, rebuilt);
        }
    }

    @Test
    void eachBlockCarriesTheDigestOfExactlyThoseBytes() throws IOException {
        Path file = write("payload.bin", CONTENT);

        try (PullSource source = PullSource.open(file, CHUNK)) {
            for (int index = 0; index < source.blockCount(); index++) {
                byte[] block = source.readBlock(index);
                assertEquals(ContentDigest.hex(block), source.blockSha256(index));
            }
            assertEquals(
                    ContentDigest.hex(CONTENT),
                    source.fileSha256(),
                    "the whole-file digest is the one the peer will verify the reassembled file against");
        }
    }

    @Test
    void aBlockOutsideTheFileIsRefusedRatherThanReadAsZeroes() throws IOException {
        Path file = write("payload.bin", CONTENT);

        try (PullSource source = PullSource.open(file, CHUNK)) {
            assertThrows(FileRejectedException.class, () -> source.readBlock(source.blockCount()));
            assertThrows(FileRejectedException.class, () -> source.readBlock(-1));
        }
    }

    /**
     * The file shrinks between opening and reading — a log rotated, a build cleaned its output. Returning a
     * short block would look like a transport bug; here it is an error the peer can act on.
     */
    @Test
    void aFileThatShrinksUnderTheReadIsAnErrorNotATruncatedBlock() throws IOException {
        Path file = write("payload.bin", CONTENT);
        PullSource source = PullSource.open(file, CHUNK);
        assertEquals(4, source.blockCount());

        Files.write(file, Arrays.copyOf(CONTENT, 10));
        assertThrows(IOException.class, () -> source.readBlock(3), "the tail no longer exists");
        source.close();
    }

    @Test
    void anEmptyFileHasNothingToPull() throws IOException {
        Path file = write("empty.bin", new byte[0]);

        assertThrows(FileRejectedException.class, () -> PullSource.open(file, CHUNK));
        assertThrows(FileRejectedException.class, () -> PullSource.open(write("x.bin", CONTENT), 0));
    }

    private Path write(String name, byte[] content) throws IOException {
        Path file = dir.resolve(name);
        Files.write(file, content);
        return file;
    }
}
