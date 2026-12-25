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

import com.lightningpom.asset.core.asset.AssetFileConflictException;
import com.lightningpom.asset.core.asset.AssetFileGateway;
import com.lightningpom.asset.core.asset.AssetFileGateway.Written;
import com.lightningpom.asset.core.asset.AssetPath;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.security.Digests;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.regex.Pattern;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.common.SftpConstants;
import org.apache.sshd.sftp.common.SftpException;

/**
 * The mutating half of the file manager: one text write, one upload, and the four single-entry operations
 * (mkdir, rename, chmod, delete).
 *
 * <p>Every write lands on a temporary sibling and is renamed into place, exactly like the editor's save. Writing
 * straight at the target would truncate it before the first byte arrived: a lost connection or a full disk then
 * leaves a half file where the customer's complete one used to be, and the caller has already been told the
 * operation succeeded. The temporary is best-effort removed on every path, including a rename the server refused.
 *
 * <p>A symbolic link is never followed. Rename moves the link itself, chmod refuses it (SFTP v3 has no lchmod, so
 * SETSTAT would change whatever it points at) and delete unlinks it; that is one rule read from four directions.
 */
final class SftpFileWriter {

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-fA-F]{64}");

    private static final String TEMP_PREFIX = ".lightningpom-write-";

    private final SftpSessionPool sessions;

    SftpFileWriter(SftpSessionPool sessions) {
        this.sessions = sessions;
    }

    Written writeText(Asset asset, AssetCredentials credentials, String path, String content, String expectedSha256) {
        if (content == null) {
            throw new IllegalArgumentException("a text write needs a body");
        }
        if (expectedSha256 == null || !SHA256_HEX.matcher(expectedSha256).matches()) {
            throw new IllegalArgumentException("expectedSha256 must be a SHA-256 hex digest; got: " + expectedSha256);
        }
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > AssetFileGateway.MAX_TEXT_BYTES) {
            throw new IllegalArgumentException(
                    "the body is " + bytes.length + " bytes; text editing stops at " + AssetFileGateway.MAX_TEXT_BYTES);
        }
        String normalized = AssetPath.normalize(path);
        return sessions.run(asset, credentials, normalized, sftp -> {
            SftpPaths.requireRegularFile(sftp, normalized);
            byte[] current = SftpFileReader.readBounded(sftp, normalized);
            if (!SftpIo.sha256(current).equalsIgnoreCase(expectedSha256)) {
                throw new AssetFileConflictException(normalized + " changed since it was read; read it again");
            }
            String temporary =
                    SftpPaths.childOf(AssetPath.parentOf(normalized), TEMP_PREFIX + UUID.randomUUID() + ".tmp");
            try {
                try (OutputStream out = sftp.write(temporary)) {
                    out.write(bytes);
                }
                replaceWith(sftp, temporary, normalized);
            } finally {
                removeQuietly(sftp, temporary);
            }
            return new Written(normalized, bytes.length, SftpIo.sha256(bytes));
        });
    }

    Written upload(Asset asset, AssetCredentials credentials, String path, Path source, boolean replace) {
        if (source == null || !Files.isRegularFile(source)) {
            throw new IllegalArgumentException("the upload source is not a readable file");
        }
        String normalized = AssetPath.normalize(path);
        return sessions.run(asset, credentials, normalized, sftp -> {
            SftpClient.Attributes existing = SftpPaths.existingOrNull(sftp, normalized);
            if (existing != null) {
                if (!replace) {
                    throw new AssetFileConflictException(normalized + " already exists; ask to replace it");
                }
                if (existing.isSymbolicLink() || existing.isDirectory()) {
                    throw new IllegalArgumentException(normalized + " is not a regular file to replace");
                }
            }
            return writeAtomically(sftp, normalized, source);
        });
    }

    void mkdir(Asset asset, AssetCredentials credentials, String path) {
        String normalized = AssetPath.normalize(path);
        if ("/".equals(normalized)) {
            throw new AssetFileConflictException("the root directory already exists");
        }
        sessions.run(asset, credentials, normalized, sftp -> {
            SftpPaths.requireParentDirectory(sftp, normalized);
            if (SftpPaths.existingOrNull(sftp, normalized) != null) {
                throw new AssetFileConflictException(normalized + " already exists");
            }
            sftp.mkdir(normalized);
            return null;
        });
    }

    void rename(Asset asset, AssetCredentials credentials, String path, String newName) {
        String normalized = AssetPath.normalize(path);
        if ("/".equals(normalized)) {
            throw new IllegalArgumentException("the root directory cannot be renamed");
        }
        String name = SftpPaths.requireBareName(newName);
        String target = SftpPaths.childOf(AssetPath.parentOf(normalized), name);
        if (target.equals(normalized)) {
            return;
        }
        sessions.run(asset, credentials, normalized, sftp -> {
            sftp.lstat(normalized);
            if (SftpPaths.existingOrNull(sftp, target) != null) {
                throw new AssetFileConflictException(target + " already exists; choose another name");
            }
            sftp.rename(normalized, target);
            return null;
        });
    }

    void chmod(Asset asset, AssetCredentials credentials, String path, int mode) {
        if (mode < 0 || mode > 0777) {
            throw new IllegalArgumentException("a mode is 0000-0777 octal; got " + Integer.toOctalString(mode));
        }
        String normalized = AssetPath.normalize(path);
        if ("/".equals(normalized)) {
            throw new IllegalArgumentException("the root directory's mode cannot be changed");
        }
        sessions.run(asset, credentials, normalized, sftp -> {
            SftpClient.Attributes attributes = sftp.lstat(normalized);
            if (attributes.isSymbolicLink()) {
                throw new IllegalArgumentException(normalized + " is a symbolic link; chmod would change what"
                        + " it points at, so it is refused");
            }
            SftpClient.Attributes update = new SftpClient.Attributes();
            update.setPermissions(mode);
            sftp.setStat(normalized, update);
            return null;
        });
    }

    void delete(Asset asset, AssetCredentials credentials, String path, boolean recursive) {
        String normalized = AssetPath.normalize(path);
        if ("/".equals(normalized)) {
            throw new IllegalArgumentException("the root directory cannot be deleted");
        }
        sessions.run(asset, credentials, normalized, sftp -> {
            SftpClient.Attributes attributes = sftp.lstat(normalized);
            if (attributes.isDirectory() && !attributes.isSymbolicLink()) {
                if (!recursive) {
                    throw new IllegalArgumentException(normalized + " is a directory; recursive=true is" + " required");
                }
                deleteTree(sftp, normalized);
            } else {
                sftp.remove(normalized);
            }
            return null;
        });
    }

    /**
     * Moves the temporary over the target. SFTP v3's rename refuses an existing target, so the overwrite form
     * is tried first; a server without that extension gets the remove-then-rename fallback, which is the one
     * place this write is not atomic and the reason the port calls the check optimistic rather than a lock.
     *
     * <p>Shared with the compressor: an archive is uploaded through this same temporary-then-rename path, so a
     * dropped connection leaves the previous archive in place rather than a truncated one.
     */
    static Written writeAtomically(SftpClient sftp, String target, Path source) throws IOException {
        String temporary = SftpPaths.childOf(AssetPath.parentOf(target), TEMP_PREFIX + UUID.randomUUID() + ".tmp");
        MessageDigest digest = Digests.newSha256();
        long copied = 0;
        byte[] buffer = new byte[SftpIo.BUFFER_BYTES];
        try {
            try (InputStream in = Files.newInputStream(source);
                    OutputStream out = sftp.write(temporary)) {
                int read;
                while ((read = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                    copied += read;
                }
            }
            replaceWith(sftp, temporary, target);
        } finally {
            removeQuietly(sftp, temporary);
        }
        return new Written(target, copied, Digests.toHex(digest.digest()));
    }

    private static void replaceWith(SftpClient sftp, String temporary, String target) throws IOException {
        try {
            sftp.rename(temporary, target, SftpClient.CopyMode.Overwrite);
        } catch (SftpException unsupported) {
            if (unsupported.getStatus() != SftpConstants.SSH_FX_OP_UNSUPPORTED
                    && unsupported.getStatus() != SftpConstants.SSH_FX_FAILURE) {
                throw unsupported;
            }
            sftp.remove(target);
            sftp.rename(temporary, target);
        }
    }

    private static void removeQuietly(SftpClient sftp, String path) {
        try {
            sftp.remove(path);
        } catch (IOException bestEffortFailure) {
            // The rename should have consumed it; if it did not, the failure that follows is the one to report.

            System.getLogger(SftpFileWriter.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /**
     * Removes a directory's contents. A child that is a link is unlinked as a link: following it would let a
     * recursive delete reach a tree the caller never named, which is the sharpest version of the old product's
     * "delete just follows the path" behaviour.
     */
    private static void deleteTree(SftpClient sftp, String directory) throws IOException {
        for (SftpClient.DirEntry entry : sftp.readDir(directory)) {
            String name = entry.getFilename();
            if (name == null || ".".equals(name) || "..".equals(name) || name.indexOf('/') >= 0) {
                continue;
            }
            String child = SftpPaths.childOf(directory, name);
            SftpClient.Attributes attributes = entry.getAttributes();
            // readdir reports a link as a link, and that is the only reading this loop uses: a link to a
            // directory therefore lands in the remove branch and is unlinked. Following it would take a stat,
            // which this code deliberately never asks for.
            if (attributes.isDirectory()) {
                deleteTree(sftp, child);
            } else {
                sftp.remove(child);
            }
        }
        sftp.rmdir(directory);
    }
}
