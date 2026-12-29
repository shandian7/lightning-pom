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
import java.nio.file.InvalidPathException;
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

    static Path requireAllowedRoot(ExecRoots roots, String absolutePath, Path candidate, Path normalized) {
        Path root = rootContaining(roots, candidate);
        if (root == null || !normalized.startsWith(root)) {
            throw refusal(absolutePath, "is not inside a directory this machine allows");
        }
        return root;
    }

    static void requireNoSymbolicLink(String absolutePath, Path root, Path normalized) {
        if (containsSymbolicLink(root, normalized)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_SYMLINK",
                    "workingDirectory",
                    "the working directory " + absolutePath + " passes through a symbolic link");
        }
    }

    static void requireDirectory(String absolutePath, Path real) {
        if (!Files.isDirectory(real)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_NOT_DIR",
                    "workingDirectory",
                    "the working directory " + absolutePath + " is not a directory");
        }
    }

    static void requireNotWorldWritable(String absolutePath, Path real) {
        if (Files.isWritable(real) && Files.isReadable(real) && worldWritable(real)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_WORLD_WRITABLE",
                    "workingDirectory",
                    "the working directory " + absolutePath + " is writable by other users on this machine");
        }
    }

    static Path parseAbsolutePath(String absolutePath) {
        Path candidate;
        try {
            candidate = Path.of(absolutePath);
        } catch (InvalidPathException notAPath) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE", "workingDirectory", "the working directory is not a path this machine can use");
        }
        if (!candidate.isAbsolute()) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE",
                    "workingDirectory",
                    "the working directory must be absolute, got " + absolutePath);
        }
        return candidate;
    }

    static CommandRefusedException refusal(String absolutePath, String reason) {
        return new CommandRefusedException(
                "EXEC_PATH_ESCAPE", "workingDirectory", "the working directory " + absolutePath + " " + reason);
    }

    static Path resolveCheckedRealPath(String absolutePath, Path root, Path normalized) {
        Path real;
        Path expected;
        try {
            real = normalized.toRealPath();
            // The root is compared in its own real form, because the operator may have declared it through a
            // link - on macOS /var is /private/var - and the segments inside it are the ones already checked
            // for links above. What this catches is a final component that is an alias for somewhere else.
            expected = root.toRealPath().resolve(root.relativize(normalized)).normalize();
        } catch (IOException unreadable) {
            throw new CommandRefusedException(
                    "EXEC_PATH_NOT_DIR",
                    "workingDirectory",
                    "the working directory " + absolutePath + " does not exist on this machine");
        }
        if (!real.equals(expected)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE",
                    "workingDirectory",
                    "the working directory " + absolutePath
                            + " resolves to a different directory than the one checked");
        }
        return real;
    }

    static Path requireRoot(String rootId, ExecRoots roots) {
        try {
            return roots.root(rootId);
        } catch (IllegalArgumentException unknownRoot) {
            throw new CommandRefusedException(
                    "EXEC_ROOT_UNKNOWN",
                    "rootId",
                    "the command asked for the execution root '" + rootId + "', which this machine does not have");
        }
    }

    static Path resolveRootedCandidate(Path normalizedRoot, String relativePath) {
        try {
            return normalizedRoot
                    .resolve(relativePath == null ? "." : relativePath)
                    .normalize();
        } catch (InvalidPathException notAPath) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE", "relativePath", "the working directory is not a path this machine can use");
        }
    }

    static void requireRootedContainment(String rootId, Path normalizedRoot, Path candidate) {
        if (!candidate.startsWith(normalizedRoot)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE",
                    "relativePath",
                    "the working directory climbs out of the execution root '" + rootId + "'");
        }
        if (containsSymbolicLink(normalizedRoot, candidate)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_SYMLINK", "relativePath", "the working directory passes through a symbolic link");
        }
    }

    static Path resolveRootedRealPath(Path root, Path candidate) {
        Path real;
        Path expected;
        try {
            real = candidate.toRealPath();
            // The root itself may have been declared through a link - on macOS a temp directory under /var
            // resolves under /private/var. Comparing the candidate's raw form would refuse every such root,
            // so the expected path is the root's own real form with the checked relative segments appended.
            // What this still catches is a final component that is an alias for somewhere else.
            expected = root.toRealPath().resolve(root.relativize(candidate)).normalize();
        } catch (IOException unreadable) {
            throw new CommandRefusedException(
                    "EXEC_PATH_NOT_DIR", "relativePath", "the working directory does not exist on this machine");
        }
        if (!real.equals(expected)) {
            throw new CommandRefusedException(
                    "EXEC_PATH_ESCAPE",
                    "relativePath",
                    "the working directory resolves to a different directory than the one checked");
        }
        return real;
    }

    static Path rootContaining(ExecRoots roots, Path candidate) {
        Path best = null;
        for (Path root : roots.roots().values()) {
            Path normalized = root.normalize();
            if (!candidate.startsWith(normalized)) {
                continue;
            }
            if (best == null || normalized.getNameCount() > best.getNameCount()) {
                best = normalized;
            }
        }
        return best;
    }
}
