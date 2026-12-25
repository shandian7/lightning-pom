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

import com.lightningpom.session.transfer.ContentDigest;
import com.lightningpom.session.transfer.FileRejectedException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * A file being sent out block by block, read from disk without ever holding the whole thing.
 *
 * <p>The old LightningPom had two ways to lose here and both are answered by a channel with a fixed buffer: it
 * re-buffered uploads with {@code multipartFile.getBytes()}, and its log/file tailing read whole content
 * into a {@code String}. A 4 GiB log on a small agent should not be an {@code OutOfMemoryError}, and with
 * this class it is a loop of {@code chunkBytes} allocations.
 *
 * <p>Short reads matter as much as size: {@code read} is called until the buffer is full, because a channel
 * is allowed to return less and the old upload code called it once, which is how a chunk arrived truncated
 * with nobody the wiser.
 */
public final class PullSource implements AutoCloseable {

    private final Path file;
    private final FileChannel channel;
    private final long sizeBytes;
    private final int chunkBytes;
    private final int blockCount;
    private String fileSha256;

    private PullSource(Path file, FileChannel channel, long sizeBytes, int chunkBytes) {
        this.file = file;
        this.channel = channel;
        this.sizeBytes = sizeBytes;
        this.chunkBytes = chunkBytes;
        this.blockCount = (int) ((sizeBytes + chunkBytes - 1) / chunkBytes);
    }

    public static PullSource open(Path file, int chunkBytes) throws IOException {
        if (chunkBytes <= 0) {
            throw new FileRejectedException("chunk size must be positive");
        }
        FileChannel channel = FileChannel.open(file, StandardOpenOption.READ);
        try {
            long size = channel.size();
            if (size == 0) {
                throw new FileRejectedException("an empty file has nothing to pull from " + file.getFileName());
            }
            return new PullSource(file, channel, size, chunkBytes);
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    public int chunkBytes() {
        return chunkBytes;
    }

    public long sizeBytes() {
        return sizeBytes;
    }

    public int blockCount() {
        return blockCount;
    }

    /**
     * The digest of the whole file, computed once, streaming. It travels in the open frame so the peer can
     * verify the reassembled file rather than only the blocks.
     */
    public String fileSha256() throws IOException {
        if (fileSha256 == null) {
            fileSha256 = ContentDigest.hexOfEntireFile(file);
        }
        return fileSha256;
    }

    public byte[] readBlock(int index) throws IOException {
        if (index < 0 || index >= blockCount) {
            throw new FileRejectedException("block " + index + " is outside a file of " + blockCount + " blocks");
        }
        int length = index == blockCount - 1 ? (int) (sizeBytes - (long) index * chunkBytes) : chunkBytes;
        ByteBuffer buffer = ByteBuffer.allocate(length);
        long offset = (long) index * chunkBytes;
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, offset);
            if (read < 0) {
                throw new IOException("file " + file.getFileName() + " ended inside block " + index);
            }
            offset += read;
        }
        return buffer.array();
    }

    public String blockSha256(int index) throws IOException {
        return ContentDigest.hex(readBlock(index));
    }

    @Override
    public void close() throws IOException {
        if (channel.isOpen()) {
            channel.close();
        }
    }
}
