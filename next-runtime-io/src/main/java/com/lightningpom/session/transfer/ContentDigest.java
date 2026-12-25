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
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * SHA-256 in hex, over a buffer or over a file, without ever holding the file in memory.
 *
 * <p>The streaming half is the point: a whole file arriving as one {@code byte[]} is how the old LightningPom
 * turned a large download into an {@code OutOfMemoryError}, and it is easy to do by accident with
 * {@code Files.readAllBytes}. Callers that need a digest of file content get a fixed buffer instead.
 */
public final class ContentDigest {

    private static final int BUFFER_BYTES = 8_192;

    private ContentDigest() {}

    public static String hex(byte[] content) {
        return toHex(newDigest().digest(content));
    }

    public static String hexOfEntireFile(Path file) throws IOException {
        MessageDigest digest = newDigest();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[BUFFER_BYTES];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return toHex(digest.digest());
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable on this JVM", e);
        }
    }

    private static String toHex(byte[] digest) {
        return HexFormat.of().formatHex(digest);
    }
}
