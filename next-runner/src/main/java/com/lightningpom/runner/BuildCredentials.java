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
package com.lightningpom.runner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.List;
import java.util.Set;

/** The temporary credential helpers' own text and permissions; their paths are created and removed by the build. */
final class BuildCredentials {

    private static final System.Logger LOG = System.getLogger(SystemBuildDaemon.class.getName());

    private BuildCredentials() {}

    /**
     * The askpass script holds no secret: git calls it with the prompt, and it answers from the two
     * environment variables this process alone carries. The script is executable and removed with the build.
     */
    static void askpass(Path script) throws IOException {
        Files.writeString(script, """
                #!/bin/sh
                case "$1" in
                  *Username*) printf '%s' "$LIGHTNINGPOM_GIT_USERNAME" ;;
                  *) printf '%s' "$LIGHTNINGPOM_GIT_PASSWORD" ;;
                esac
                """, StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(
                    script,
                    Set.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE));
        } catch (UnsupportedOperationException bestEffortFailure) {
            // A filesystem without POSIX permissions still runs the script; the secret is in the environment.

            LOG.log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /** The askpass script's path, created in the build's own directory and removed with the build. */
    static Path writeAskpass(Path buildDir, List<Path> helpers) throws IOException {
        Path script = Files.createTempFile(buildDir, "askpass-", ".sh");
        helpers.add(script);
        askpass(script);
        return script;
    }

    /** The row's PEM anchor as a file the client reads through {@code ssl-authority-files}. */
    static Path writeTrustAnchor(Path dir, String pem, List<Path> helpers) throws IOException {
        Path anchor = Files.createTempFile(dir, "trust-", ".pem");
        helpers.add(anchor);
        ownerOnly(anchor);
        Files.writeString(anchor, pem.endsWith("\n") ? pem : pem + "\n", StandardCharsets.UTF_8);
        return anchor;
    }

    /** The identity file an SSH client reads; owner-only and removed when the build ends. */
    static Path writeIdentity(Path buildDir, String privateKey, List<Path> helpers) throws IOException {
        Path identity = Files.createTempFile(buildDir, "identity-", ".key");
        helpers.add(identity);
        ownerOnly(identity);
        Files.writeString(identity, privateKey.endsWith("\n") ? privateKey : privateKey + "\n", StandardCharsets.UTF_8);
        return identity;
    }

    /** Owner-only where the filesystem supports it; elsewhere the file lives in the build's own directory. */
    static void ownerOnly(Path file) throws IOException {
        try {
            Files.setPosixFilePermissions(
                    file, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException bestEffortFailure) {
            // Owner-only is the POSIX shape; elsewhere the file is still in the build's own directory and is
            // removed when the build ends.

            LOG.log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
