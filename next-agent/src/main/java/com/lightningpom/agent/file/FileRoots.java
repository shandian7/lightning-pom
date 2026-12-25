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
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The only place on the agent where a peer-supplied path becomes a {@link Path}.
 *
 * <p>This exists because the old implementation had a path check — {@code checkSlip} — that was anchored to
 * the system temp directory instead of the directory being managed, and was called from four places while
 * the file manager called from none: an absolute path went straight into {@code FileUtil.move}. A guard
 * that callers may forget is not a boundary, so here the constructor of every file operation takes a
 * {@code FileRoots} and no path reaches the disk without passing through {@link #resolve}.
 *
 * <p>Two further choices are deliberate. Roots are configured by the operator and a machine with none has
 * file transfer <em>off</em>, because "any path the caller names" is not a policy. And a write never
 * creates a directory: the parent must already exist inside a root, so a transfer cannot reshape the tree
 * an operator did not expose.
 */
public final class FileRoots {

    /**
     * What the old LightningPom's server happily accepted for an agent that refused it. Kept here as the default so
     * a deployment that says nothing still has a stated number rather than no number.
     */
    public static final long DEFAULT_MAX_FILE_BYTES = 268_435_456L;

    private enum Purpose {
        READ,
        WRITE,
        /**
         * The third purpose: a path the agent is willing to take a file away from. It is separate from
         * {@code WRITE} because a write creates or replaces and a delete removes, and a machine may be
         * configured for either.
         */
        DELETE
    }

    private final Map<String, Path> roots;
    private final long maxFileBytes;

    private FileRoots(Map<String, Path> roots, long maxFileBytes) {
        this.roots = Collections.unmodifiableMap(roots);
        this.maxFileBytes = maxFileBytes;
    }

    /**
     * Parses {@code id=/absolute/path,other=/another/path}. Ids are what travels on the wire; the local
     * paths never leave the agent.
     */
    public static FileRoots parse(String spec, long maxFileBytes) {
        Map<String, Path> roots = new LinkedHashMap<>();
        for (String entry : spec == null ? List.<String>of() : List.of(spec.split(","))) {
            String item = entry.trim();
            if (item.isEmpty()) {
                continue;
            }
            int separator = item.indexOf('=');
            if (separator < 1) {
                throw new IllegalArgumentException("file root '" + item + "' is not id=/absolute/path");
            }
            String id = item.substring(0, separator).trim();
            Path path = Path.of(item.substring(separator + 1).trim());
            if (!path.isAbsolute()) {
                throw new IllegalArgumentException("file root '" + id + "' must be an absolute path, got " + path);
            }
            if (roots.putIfAbsent(id, path) != null) {
                throw new IllegalArgumentException("file root id '" + id + "' is configured twice");
            }
        }
        if (maxFileBytes <= 0) {
            throw new IllegalArgumentException("maxFileBytes must be positive");
        }
        return new FileRoots(roots, maxFileBytes);
    }

    public static FileRoots disabled() {
        return parse("", DEFAULT_MAX_FILE_BYTES);
    }

    public boolean enabled() {
        return !roots.isEmpty();
    }

    public Set<String> rootIds() {
        return roots.keySet();
    }

    public long maxFileBytes() {
        return maxFileBytes;
    }

    /**
     * A path the agent is willing to read.
     */
    public Path resolveForRead(String rootId, String relativePath) {
        return resolve(rootId, relativePath, Purpose.READ, 0);
    }

    /**
     * A path the agent is willing to write, where {@code declaredSize} is the size the peer says the whole
     * file will be. Refusing here is what keeps a transfer from dying halfway: a limit discovered after
     * ninety per cent of the bytes have moved is a corrupt file, not a rejection.
     */
    public Path resolveForWrite(String rootId, String relativePath, long declaredSize) {
        return resolve(rootId, relativePath, Purpose.WRITE, declaredSize);
    }

    /**
     * A path the agent is willing to list. Unlike a read, the target may be a directory, and an empty
     * path names the root itself. A link at the target is refused: a listing through it would expose a tree
     * the operator did not configure, even when the link happens to point inside the same root.
     */
    public Path resolveForBrowse(String rootId, String relativePath) {
        Path root = roots.get(rootId);
        if (root == null) {
            throw new FileRejectedException(
                    roots.isEmpty()
                            ? "this agent has no file roots configured, so file transfer is off"
                            : "unknown file root '" + rootId + "'; this agent exposes " + roots.keySet());
        }
        String text = relativePath == null ? "" : relativePath;
        if (text.isEmpty() || ".".equals(text)) {
            if (!Files.isDirectory(root)) {
                throw new FileRejectedException("the configured root is not a directory");
            }
            return root;
        }
        List<String> segments = checkedSegments(text);
        Path candidate = root.resolve(segments.getFirst());
        for (String segment : segments.subList(1, segments.size())) {
            candidate = candidate.resolve(segment);
        }
        candidate = candidate.normalize();
        if (!candidate.startsWith(root)) {
            throw new FileRejectedException("path leaves the root even after normalisation");
        }
        try {
            if (Files.isSymbolicLink(candidate)) {
                throw new FileRejectedException("refusing to browse through a link");
            }
            if (!Files.isDirectory(candidate)) {
                throw Files.notExists(candidate)
                        ? new FileAbsentException("no such directory inside the root")
                        : new FileRejectedException("not a directory");
            }
            if (!candidate.toRealPath().startsWith(root.toRealPath())) {
                throw new FileRejectedException("path reaches outside the root through a link");
            }
            return candidate;
        } catch (IOException e) {
            throw new FileRejectedException("cannot inspect the path: " + e.getMessage());
        }
    }

    /**
     * A path the agent is willing to delete.
     *
     * <p>The rules are the read ones plus two more. A link sitting at the target is refused, because
     * deleting through it would remove something outside the root the operator exposed; and a directory is
     * refused, because a release rollback removes the files it created and never a tree.
     */
    public Path resolveForDelete(String rootId, String relativePath) {
        return resolve(rootId, relativePath, Purpose.DELETE, 0);
    }

    private Path resolve(String rootId, String relativePath, Purpose purpose, long declaredSize) {
        Path root = roots.get(rootId);
        if (root == null) {
            throw new FileRejectedException(
                    roots.isEmpty()
                            ? "this agent has no file roots configured, so file transfer is off"
                            : "unknown file root '" + rootId + "'; this agent exposes " + roots.keySet());
        }
        if (declaredSize < 0) {
            throw new FileRejectedException("declared size must not be negative");
        }
        if (declaredSize > maxFileBytes) {
            throw new FileRejectedException(
                    "declared size " + declaredSize + " exceeds this agent's limit of " + maxFileBytes + " bytes");
        }

        List<String> segments = checkedSegments(relativePath);
        Path candidate = root.resolve(segments.getFirst());
        for (String segment : segments.subList(1, segments.size())) {
            candidate = candidate.resolve(segment);
        }
        candidate = candidate.normalize();
        if (!candidate.startsWith(root)) {
            throw new FileRejectedException("path leaves the root even after normalisation");
        }

        try {
            return switch (purpose) {
                case READ -> existingForRead(candidate, root);
                case WRITE -> writable(candidate, root);
                case DELETE -> deletable(candidate, root);
            };
        } catch (IOException e) {
            throw new FileRejectedException("cannot inspect the path: " + e.getMessage());
        }
    }

    /**
     * Rejects everything that could be reinterpreted later: an absolute path in any of the three shapes the
     * old code accepted, NUL (which {@code argv} already bans for the same reason), control characters, and
     * {@code ..} as a literal segment — the check that a resolved path still sits inside its root would also
     * catch it, and both are kept because one of them stops working the day someone normalises early.
     */
    private static List<String> checkedSegments(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new FileRejectedException("path is required");
        }
        if (relativePath.indexOf('\0') >= 0) {
            throw new FileRejectedException("path must not contain NUL");
        }
        for (int index = 0; index < relativePath.length(); index++) {
            if (relativePath.charAt(index) < 0x20) {
                throw new FileRejectedException("path must not contain control characters");
            }
        }
        String text = relativePath.replace('\\', '/');
        if (text.startsWith("/") || relativePath.matches("^[A-Za-z]:.*")) {
            throw new FileRejectedException("an absolute path is not accepted; address files relative to a root");
        }
        if (text.endsWith("/")) {
            // String.split would have dropped this silently, and a trailing slash means a directory, which
            // is not what a file transfer addresses.
            throw new FileRejectedException("path must not end in a slash");
        }

        List<String> segments = new ArrayList<>();
        for (String segment : text.split("/")) {
            if (segment.isEmpty()) {
                throw new FileRejectedException("path must not have empty segments (double slash or trailing slash)");
            }
            if ("..".equals(segment)) {
                throw new FileRejectedException("path must not climb out of its root with ..");
            }
            if (!".".equals(segment)) {
                segments.add(segment);
            }
        }
        if (segments.isEmpty()) {
            throw new FileRejectedException("path addresses the root itself, which is not a file");
        }
        return segments;
    }

    private static Path existingForRead(Path candidate, Path root) throws IOException {
        if (!Files.isRegularFile(candidate)) {
            throw Files.notExists(candidate)
                    ? new FileAbsentException("no such file inside the root")
                    : new FileRejectedException("not a regular file");
        }
        // The real path is only a question to ask, not an answer to hand back: returning it would let a
        // configured /var path turn into /private/var and have the caller's later comparisons disagree
        // with their own configuration.
        if (!candidate.toRealPath().startsWith(root.toRealPath())) {
            throw new FileRejectedException("path reaches outside the root through a link");
        }
        return candidate;
    }

    /**
     * The delete counterpart of {@link #existingForRead}: the file has to be there, has to be a regular
     * file, and has to sit inside the root once the links are followed.
     *
     * <p>The reason for a missing file is worded differently from the read side on purpose. The read side
     * says "no such file inside the root" and the control plane reads that sentence to decide whether a
     * release created this file or replaced it; a delete that said the same thing would leave two doors
     * answering one question.
     */
    private static Path deletable(Path candidate, Path root) throws IOException {
        if (Files.isSymbolicLink(candidate)) {
            throw new FileRejectedException("refusing to delete through a link that already sits at the target");
        }
        if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAbsentException("there is no such file inside the root to delete");
        }
        if (!Files.isRegularFile(candidate)) {
            throw new FileRejectedException("the target is not a regular file");
        }
        if (!candidate.toRealPath().startsWith(root.toRealPath())) {
            throw new FileRejectedException("path reaches outside the root through a link");
        }
        return candidate;
    }

    private static Path writable(Path candidate, Path root) throws IOException {
        Path realRoot = root.toRealPath();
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
        if (!parent.toRealPath().startsWith(realRoot)) {
            throw new FileRejectedException("path reaches outside the root through a link");
        }
        return candidate;
    }
}
