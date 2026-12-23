package com.lightningpom.ai.controlplane.mcp.client;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Counts bytes as they are read and fails before the byte beyond the budget is returned. */
final class BoundedInputStream extends FilterInputStream {

    private final int maxBytes;
    private long count;

    BoundedInputStream(InputStream in, int maxBytes) {
        super(in);
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        this.maxBytes = maxBytes;
    }

    @Override
    public int read() throws IOException {
        int value = super.read();
        if (value >= 0) {
            consumed(1);
        }
        return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        int read = super.read(buffer, offset, length);
        if (read > 0) {
            consumed(read);
        }
        return read;
    }

    long bytesRead() {
        return count;
    }

    private void consumed(int bytes) throws ResponseTooLargeException {
        count += bytes;
        if (count > maxBytes) {
            throw new ResponseTooLargeException();
        }
    }
}
