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
package com.lightningpom.asset.controlplane.asset;

import com.lightningpom.core.security.Digests;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * The byte-level decisions every SFTP operation shares: one buffer size, a bounded copy, the UTF-8 text rule, the
 * platform's one SHA-256 spelling and the best-effort cleanup of local staging files.
 *
 * <p>They live together because they are the same decision read from several directions - a body is UTF-8 or it is
 * refused, a copy stops at its ceiling, a temporary file is removed whatever the request answered - and two copies
 * of one of them would let the refusal message disagree with the check that produced it.
 */
final class SftpIo {

    static final int BUFFER_BYTES = 8_192;

    private SftpIo() {}

    static String decodeUtf8(String path, byte[] bytes) {
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException failure) {
            throw new IllegalArgumentException(path + " is not valid UTF-8, so it does not open as text", failure);
        }
    }

    static String sha256(byte[] bytes) {
        return Digests.sha256Hex(bytes);
    }

    static long copyBounded(InputStream in, OutputStream out, long max, String path) throws IOException {
        byte[] buffer = new byte[BUFFER_BYTES];
        long copied = 0;
        int read;
        while ((read = in.read(buffer)) > 0) {
            copied += read;
            if (copied > max) {
                throw new IllegalArgumentException(path + " grew past " + max + " bytes");
            }
            out.write(buffer, 0, read);
        }
        return copied;
    }

    static void discard(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException bestEffortFailure) {
            // A temp file that cannot be removed is the JVM's cleanup's problem, not this request's answer.

            System.getLogger(SftpIo.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    static void discardTree(Path directory) {
        if (directory == null) {
            return;
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException bestEffortFailure) {
                    // Same as above: swallow the cleanup, keep the request's own answer.

                    System.getLogger(SftpIo.class.getName())
                            .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
                }
            });
        } catch (IOException bestEffortFailure) {
            // Same as above.

            System.getLogger(SftpIo.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
