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
package com.lightningpom.agent.exec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Platform path probes used by {@link ExecutionPolicy}: /proc working directory, symlinks and POSIX mode. */
final class ExecutionPathChecks {

    private ExecutionPathChecks() {}

    /**
     * Where a running child actually is, on the platforms that say. Linux exposes it as a symbolic link
     * under {@code /proc}; nothing else is available through the JDK, so the answer is null there and the
     * caller treats the check as unavailable rather than as passed.
     */
    static Path workingDirectoryOf(Process process) {
        try {
            Path link = Path.of("/proc", Long.toString(process.pid()), "cwd");
            if (!Files.isReadable(link)) {
                return null;
            }
            return Files.readSymbolicLink(link);
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    /** Whether any segment between the root and the path is a symbolic link. */
    static boolean containsSymbolicLink(Path root, Path candidate) {
        Path current = root;
        for (Path segment : root.relativize(candidate)) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                return true;
            }
        }
        return false;
    }

    static boolean worldWritable(Path directory) {
        try {
            Object permissions = Files.getAttribute(directory, "unix:mode", LinkOption.NOFOLLOW_LINKS);
            if (permissions instanceof Integer mode) {
                return (mode & 022) != 0;
            }
        } catch (IOException | UnsupportedOperationException | SecurityException notPosix) {
            // A filesystem without POSIX permissions cannot be judged by them; the containment and symlink
            // checks above still apply, and refusing everything would be worse than not judging this one.
            return false;
        }
        return false;
    }
}
