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

import com.lightningpom.session.transfer.FileAbsentException;
import com.lightningpom.session.transfer.FileRejectedException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Per-purpose filesystem checks on a root-confined candidate path for {@link FileRoots}. */
final class FileRootTargets {

    private FileRootTargets() {}

    static Path browseable(Path candidate, Path root) throws IOException {
        if (Files.isSymbolicLink(candidate)) {
            throw new FileRejectedException("refusing to browse through a link");
        }
        if (!Files.isDirectory(candidate)) {
            throw missingDirectoryOrRejected(candidate);
        }
        requireRealPathInsideRoot(candidate, root);
        return candidate;
    }

    static Path existingForRead(Path candidate, Path root) throws IOException {
        if (!Files.isRegularFile(candidate)) {
            throw Files.notExists(candidate)
                    ? new FileAbsentException("no such file inside the root")
                    : new FileRejectedException("not a regular file");
        }
        // The real path is only a question to ask, not an answer to hand back: returning it would let a
        // configured /var path turn into /private/var and have the caller's later comparisons disagree
        // with their own configuration.
        requireRealPathInsideRoot(candidate, root);
        return candidate;
    }

    static Path deletable(Path candidate, Path root) throws IOException {
        if (Files.isSymbolicLink(candidate)) {
            throw new FileRejectedException("refusing to delete through a link that already sits at the target");
        }
        if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAbsentException("there is no such file inside the root to delete");
        }
        if (!Files.isRegularFile(candidate)) {
            throw new FileRejectedException("the target is not a regular file");
        }
        requireRealPathInsideRoot(candidate, root);
        return candidate;
    }

    static Path writable(Path candidate, Path root) throws IOException {
        if (Files.isSymbolicLink(candidate)) {
            throw new FileRejectedException("refusing to write through a link that already sits at the target");
        }
        if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(candidate)) {
            throw new FileRejectedException("target exists and is not a regular file");
        }
        // The check starts at the parent, not at the candidate: an existing target is a legitimate thing to
        // overwrite, and a walk that begins with the target stops there and mistakes it for a missing
        // directory — which is exactly how the first version of this method broke a plain re-upload.
        Path parent = candidate.getParent();
        if (parent == null || !Files.isDirectory(parent)) {
            throw new FileRejectedException("the directory the write would land in does not exist yet;"
                    + " the agent does not create directories");
        }
        requireRealPathInsideRoot(parent, root);
        return candidate;
    }

    private static void requireRealPathInsideRoot(Path candidate, Path root) throws IOException {
        if (!candidate.toRealPath().startsWith(root.toRealPath())) {
            throw new FileRejectedException("path reaches outside the root through a link");
        }
    }

    private static FileRejectedException missingDirectoryOrRejected(Path candidate) {
        return Files.notExists(candidate)
                ? new FileAbsentException("no such directory inside the root")
                : new FileRejectedException("not a directory");
    }
}
