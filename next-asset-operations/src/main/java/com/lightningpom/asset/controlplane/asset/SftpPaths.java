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

import com.lightningpom.asset.core.asset.AssetFileGateway;
import com.lightningpom.asset.core.asset.AssetFileNotFoundException;
import com.lightningpom.asset.core.asset.AssetPath;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.common.SftpConstants;
import org.apache.sshd.sftp.common.SftpException;

/**
 * The two boundaries a path has to cross before this adapter acts on it: the remote POSIX path it sends over SFTP,
 * and the archive entry name it turns into a local staging path.
 *
 * <p>Both are safety decisions rather than string handling. A remote target is {@code lstat}-ed before it is read
 * or written, so a symbolic link is reported and refused instead of being followed; an archive name is refused
 * when it is absolute, escapes with {@code ..} or carries a character (a colon, a backslash, a line break) that
 * means one thing to a POSIX host and another to a Windows control plane. Keeping the checks in one class is what
 * stops two operations from disagreeing about either rule.
 */
final class SftpPaths {

    private SftpPaths() {}

    static SftpClient.Attributes existingOrNull(SftpClient sftp, String path) throws IOException {
        try {
            return sftp.lstat(path);
        } catch (SftpException absent) {
            if (absent.getStatus() == SftpConstants.SSH_FX_NO_SUCH_FILE
                    || absent.getStatus() == SftpConstants.SSH_FX_NO_SUCH_PATH) {
                return null;
            }
            throw absent;
        }
    }

    static SftpClient.Attributes requireRegularFile(SftpClient sftp, String path) throws IOException {
        SftpClient.Attributes attributes = sftp.lstat(path);
        if (attributes.isSymbolicLink()) {
            throw new IllegalArgumentException(path + " is a symbolic link; following links is not enabled");
        }
        if (!attributes.isRegularFile()) {
            throw new IllegalArgumentException(path + " is not a regular file");
        }
        return attributes;
    }

    static void requireExistingDirectory(SftpClient sftp, String path) throws IOException {
        SftpClient.Attributes attributes = sftp.lstat(path);
        if (attributes.isSymbolicLink()) {
            throw new IllegalArgumentException(path + " is a symbolic link; following links is not enabled");
        }
        if (!attributes.isDirectory()) {
            throw new IllegalArgumentException(path + " is not a directory");
        }
    }

    static void requireParentDirectory(SftpClient sftp, String path) throws IOException {
        String parent = AssetPath.parentOf(path);
        SftpClient.Attributes attributes = parent == null ? null : existingOrNull(sftp, parent);
        if (attributes == null) {
            throw new AssetFileNotFoundException("parent directory " + parent + " does not exist");
        }
        if (!attributes.isDirectory()) {
            throw new IllegalArgumentException("parent " + parent + " is not a directory");
        }
    }

    static String childOf(String directory, String name) {
        return "/".equals(directory) ? "/" + name : directory + "/" + name;
    }

    static String requireBareName(String newName) {
        if (newName == null || newName.isBlank()) {
            throw new IllegalArgumentException("a new name is required");
        }
        if (newName.contains("/")
                || newName.indexOf('\0') >= 0
                || newName.indexOf('\n') >= 0
                || newName.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("a new name is one path segment, not a path: " + newName);
        }
        if (".".equals(newName) || "..".equals(newName)) {
            throw new IllegalArgumentException("a new name cannot be . or ..");
        }
        return newName;
    }

    /**
     * A zip/tar name as a relative POSIX path. Absolute names and {@code ..} segments are refused rather than
     * normalized away: an entry that tries to leave the target is the archive-slip attack, and losing it silently
     * would extract a tree the operator did not ask for.
     *
     * <p>A colon is refused in every segment, not only at the start. The control plane runs on Windows too, where
     * {@code resolve("C:/evil")} is an absolute path and {@code C:evil} is a drive-relative one; both leave the
     * staging directory without containing {@code ..}. A POSIX name with a colon is therefore refused as well -
     * the platform takes the safe direction, and the price is stated rather than silently paid.
     */
    static String safeRelative(String raw, String format) {
        requireSafeEntryName(raw, format);
        Deque<String> parts = archiveSegments(raw, format);
        if (parts.size() > AssetFileGateway.MAX_ARCHIVE_DEPTH) {
            throw new IllegalArgumentException("the " + format + " entry " + raw + " nests deeper than "
                    + AssetFileGateway.MAX_ARCHIVE_DEPTH + " levels");
        }
        return parts.isEmpty() ? null : String.join("/", parts);
    }

    private static void requireSafeEntryName(String raw, String format) {
        if (raw == null) {
            throw new IllegalArgumentException("the " + format + " archive holds an entry without a name");
        }
        if (raw.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("the " + format + " entry " + raw + " contains a backslash");
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\0' || c == '\n' || c == '\r') {
                throw new IllegalArgumentException("the " + format + " entry contains NUL or a line break");
            }
        }
        if (raw.startsWith("/")) {
            throw new IllegalArgumentException("the " + format + " entry " + raw + " is absolute");
        }
    }

    private static Deque<String> archiveSegments(String raw, String format) {
        Deque<String> parts = new ArrayDeque<>();
        for (String segment : raw.split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                throw new IllegalArgumentException(
                        "the " + format + " entry " + raw + " escapes the target" + " directory");
            }
            if (segment.indexOf(':') >= 0) {
                throw new IllegalArgumentException("the " + format + " entry " + raw + " contains a colon, which"
                        + " is a drive separator on a Windows control plane");
            }
            parts.addLast(segment);
        }
        return parts;
    }

    /**
     * The staging directory is the boundary, not a prefix to be trusted. {@code resolve} alone does not enforce it
     * on every platform, so every resolved path is checked before a byte is written or read.
     */
    static Path resolveWithin(Path staging, String name) {
        Path root = staging.toAbsolutePath().normalize();
        Path target = root.resolve(name).normalize();
        if (!target.startsWith(root)) {
            throw new IllegalArgumentException(
                    "the archive entry " + name + " resolves outside the staging" + " directory");
        }
        return target;
    }

    static void registerParents(String name, Set<String> directories) {
        int slash = name.lastIndexOf('/');
        while (slash > 0) {
            String parent = name.substring(0, slash);
            if (!directories.add(parent)) {
                return;
            }
            slash = parent.lastIndexOf('/');
        }
    }
}
