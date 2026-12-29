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
import com.lightningpom.asset.core.asset.AssetFileGateway.Downloaded;
import com.lightningpom.asset.core.asset.AssetFileGateway.Entry;
import com.lightningpom.asset.core.asset.AssetFileGateway.Listing;
import com.lightningpom.asset.core.asset.AssetFileGateway.TextFile;
import com.lightningpom.asset.core.asset.AssetPath;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.security.Digests;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.apache.sshd.sftp.client.SftpClient;

/**
 * The read half of the file manager: listing one directory, opening one text body, downloading one file.
 *
 * <p>What the listing reports and what reads may do are intentionally different: a link is listed with its target
 * text, but reading through it is refused. The old product followed the link, which made the editor's save write
 * to a path the operator never saw; here the two facts cannot be confused.
 */
final class SftpFileReader {

    /** Directories first, then names case-insensitively - the order a browser is read in, not a server's. */
    private static final Comparator<Entry> BY_BROWSER_ORDER = Comparator.comparing(
                    (Entry entry) -> !"DIR".equals(entry.type()))
            .thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(Entry::name);

    private final SftpSessionPool sessions;
    private final int maxEntries;

    SftpFileReader(SftpSessionPool sessions, int maxEntries) {
        if (maxEntries < 1) {
            throw new IllegalArgumentException("a listing has to hold at least one entry");
        }
        this.sessions = sessions;
        this.maxEntries = maxEntries;
    }

    Listing list(Asset asset, AssetCredentials credentials, String path) {
        String normalized = AssetPath.normalize(path);
        List<Entry> entries = sessions.run(asset, credentials, normalized, sftp -> {
            requireListableDirectory(sftp, normalized);
            List<Entry> collected = new ArrayList<>();
            for (SftpClient.DirEntry listed : sftp.readDir(normalized)) {
                String name = listed.getFilename();
                if (name == null || ".".equals(name) || "..".equals(name) || name.indexOf('/') >= 0) {
                    continue;
                }
                // Checked before the entry is read further, and while the directory is still being listed:
                // MINA's readDir is lazy, so refusing here stops the walk instead of paying for a link read and
                // a row per name first. The cap counts listed names, which is what the response carries.
                if (collected.size() >= maxEntries) {
                    throw new IllegalArgumentException("the directory holds more than " + maxEntries
                            + " entries; the file manager refuses to build a listing that large, so browse a"
                            + " narrower path");
                }
                collected.add(readEntry(sftp, normalized, name, listed.getAttributes()));
            }
            return collected;
        });
        entries.sort(BY_BROWSER_ORDER);
        return new Listing(normalized, AssetPath.parentOf(normalized), entries);
    }

    private static void requireListableDirectory(SftpClient sftp, String normalized) throws IOException {
        SftpClient.Attributes self = sftp.lstat(normalized);
        if (self.isSymbolicLink()) {
            throw new IllegalArgumentException(normalized + " is a symbolic link; following links is not" + " enabled");
        }
        if (!self.isDirectory()) {
            throw new IllegalArgumentException(normalized + " is not a directory");
        }
    }

    private static Entry readEntry(SftpClient sftp, String normalized, String name, SftpClient.Attributes attributes)
            throws IOException {
        String link = null;
        if (attributes.isSymbolicLink()) {
            try {
                link = sftp.readLink(SftpPaths.childOf(normalized, name));
            } catch (IOException bestEffortFailure) {
                // A link whose target cannot be read is still a link; the listing says so and the
                // text column stays empty rather than the whole directory failing.

                System.getLogger(SftpFileReader.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        }
        return new Entry(
                name,
                typeOf(attributes),
                attributes.getSize(),
                modified(attributes),
                mode(attributes),
                attributes.getOwner(),
                attributes.getGroup(),
                link,
                attributes.isRegularFile() && attributes.getSize() <= AssetFileGateway.MAX_TEXT_BYTES);
    }

    TextFile readText(Asset asset, AssetCredentials credentials, String path) {
        String normalized = AssetPath.normalize(path);
        return sessions.run(asset, credentials, normalized, sftp -> {
            SftpClient.Attributes attributes = SftpPaths.requireRegularFile(sftp, normalized);
            if (attributes.getSize() > AssetFileGateway.MAX_TEXT_BYTES) {
                throw new IllegalArgumentException(normalized + " is " + attributes.getSize() + " bytes; text"
                        + " editing stops at " + AssetFileGateway.MAX_TEXT_BYTES + ", so download it instead");
            }
            byte[] bytes = readBounded(sftp, normalized);
            for (byte value : bytes) {
                if (value == 0) {
                    throw new IllegalArgumentException(normalized + " contains NUL; it is not a text file");
                }
            }
            String content = SftpIo.decodeUtf8(normalized, bytes);
            return new TextFile(
                    normalized,
                    content,
                    SftpIo.sha256(bytes),
                    bytes.length,
                    mode(attributes),
                    modified(attributes),
                    attributes.getOwner(),
                    attributes.getGroup());
        });
    }

    Downloaded download(Asset asset, AssetCredentials credentials, String path, Path destination) {
        String normalized = AssetPath.normalize(path);
        return sessions.run(asset, credentials, normalized, sftp -> {
            SftpPaths.requireRegularFile(sftp, normalized);
            MessageDigest digest = Digests.newSha256();
            long copied = 0;
            byte[] buffer = new byte[SftpIo.BUFFER_BYTES];
            try (InputStream in = sftp.read(normalized);
                    OutputStream out = Files.newOutputStream(destination)) {
                int read;
                while ((read = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                    copied += read;
                }
            }
            return new Downloaded(copied, Digests.toHex(digest.digest()));
        });
    }

    /**
     * Reads at most one byte past the text ceiling. Checking {@code lstat}'s size first is not enough on its own:
     * a file can grow between the two calls, and a read that trusted the earlier number would put an unbounded
     * file in memory. The writer shares this read because the two operations must agree on what "the current body"
     * means.
     */
    static byte[] readBounded(SftpClient sftp, String path) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[SftpIo.BUFFER_BYTES];
        try (InputStream in = sftp.read(path)) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                if (out.size() + read > AssetFileGateway.MAX_TEXT_BYTES) {
                    throw new IllegalArgumentException(path + " grew past " + AssetFileGateway.MAX_TEXT_BYTES
                            + " bytes while it" + " was being read; download it instead");
                }
                out.write(buffer, 0, read);
            }
        }
        return out.toByteArray();
    }

    private static String typeOf(SftpClient.Attributes attributes) {
        if (attributes.isSymbolicLink()) {
            return "LINK";
        }
        if (attributes.isDirectory()) {
            return "DIR";
        }
        return attributes.isRegularFile() ? "FILE" : "OTHER";
    }

    private static String mode(SftpClient.Attributes attributes) {
        return attributes.getFlags().contains(SftpClient.Attribute.Perms)
                // Special bits are part of the truth a listing reports. Masking them to 0777 showed a 4755 binary
                // as 0755, and an editor that wrote that value back silently dropped setuid - a privilege change
                // nobody asked for. chmod still accepts only 0000-0777 and says so; showing the real mode is what
                // lets the operator see why.
                ? "%04o".formatted(attributes.getPermissions() & 07777)
                : null;
    }

    private static Instant modified(SftpClient.Attributes attributes) {
        return attributes.getModifyTime() == null
                ? null
                : attributes.getModifyTime().toInstant();
    }
}
