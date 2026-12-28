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
import com.lightningpom.asset.core.asset.AssetFileGateway.ExtractReport;
import com.lightningpom.asset.core.asset.AssetFilePartialOperationException;
import com.lightningpom.asset.core.asset.AssetPath;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.sshd.sftp.client.SftpClient;

/**
 * The extraction half of the file manager: download one archive, expand it into a local staging directory under
 * the name rules, then upload the tree into an existing remote directory.
 *
 * <p>The order is the safety property. Nothing is written to the host until the whole archive has been read and
 * every name validated, so a zip-slip, a link entry or a malformed archive refuses the request with no remote
 * half-state. The one exception is deliberate and visible: once uploads begin, a later failure cannot be rolled
 * back, so the refusal carries how many files landed ({@link AssetFilePartialOperationException}).
 *
 * <p>Archive bytes, expanded bytes and entry counts are bounded by the port's constants, all three because they
 * bound the same shape: a small-file bomb read back into the control plane's process.
 */
final class SftpArchiveExtractor {

    private final SftpSessionPool sessions;
    private final SftpArchiveBudget budget;

    SftpArchiveExtractor(SftpSessionPool sessions, SftpArchiveBudget budget) {
        this.sessions = sessions;
        this.budget = budget;
    }

    ExtractReport extract(
            Asset asset, AssetCredentials credentials, String archivePath, String targetPath, boolean replace) {
        SftpArchiveBudget.Lease lease = budget.begin("extract");
        try {
            return extractWithin(asset, credentials, archivePath, targetPath, replace, lease);
        } finally {
            lease.close();
        }
    }

    private ExtractReport extractWithin(
            Asset asset,
            AssetCredentials credentials,
            String archivePath,
            String targetPath,
            boolean replace,
            SftpArchiveBudget.Lease lease) {
        String archive = AssetPath.normalize(archivePath);
        String target = AssetPath.normalize(targetPath);
        String lower = archive.toLowerCase(Locale.ROOT);
        boolean zip = lower.endsWith(".zip");
        boolean tarGz = lower.endsWith(".tar.gz") || lower.endsWith(".tgz");
        if (!zip && !tarGz) {
            throw new IllegalArgumentException(archive + " is not a .zip, .tar.gz or .tgz archive");
        }
        StagedLocals locals = new StagedLocals();
        try {
            return sessions.run(asset, credentials, archive, sftp -> {
                SftpClient.Attributes info = SftpPaths.requireRegularFile(sftp, archive);
                if (info.getSize() > AssetFileGateway.MAX_ARCHIVE_BYTES) {
                    throw new IllegalArgumentException(archive + " is " + info.getSize() + " bytes; one extraction"
                            + " accepts at most " + AssetFileGateway.MAX_ARCHIVE_BYTES);
                }
                SftpPaths.requireExistingDirectory(sftp, target);
                Staged staged = stageLocally(sftp, archive, zip, locals, lease);
                precheckRemote(sftp, target, staged, replace);
                return upload(sftp, target, staged, locals.staging);
            });
        } finally {
            SftpIo.discard(locals.archive);
            SftpIo.discardTree(locals.staging);
        }
    }

    private static Staged stageLocally(
            SftpClient sftp, String archive, boolean zip, StagedLocals locals, SftpArchiveBudget.Lease lease)
            throws IOException {
        locals.archive = Files.createTempFile("lightningpom-archive-", ".bin");
        try (InputStream in = sftp.read(archive);
                OutputStream out = Files.newOutputStream(locals.archive)) {
            SftpIo.copyBounded(in, out, AssetFileGateway.MAX_ARCHIVE_BYTES, archive);
        }
        lease.add(Files.size(locals.archive));
        locals.staging = Files.createTempDirectory("lightningpom-extract-");
        try {
            return unpack(locals.archive, zip, locals.staging, lease);
        } catch (IOException malformed) {
            // A file that is not the archive its name claims is the caller's request being wrong, not the
            // host being unreachable. Local staging failures are rare enough that this sentence is still
            // the more honest one; the alternative classified a corrupt zip as a 503.
            throw new IllegalArgumentException(
                    archive + " is not a readable " + (zip ? "zip" : "tar.gz") + " archive", malformed);
        }
    }

    private static ExtractReport upload(SftpClient sftp, String target, Staged staged, Path staging) {
        int uploaded = 0;
        long bytes = 0;
        try {
            for (String directory : staged.directories()) {
                ensureRemoteDirectory(sftp, SftpPaths.childOf(target, directory));
            }
            for (String file : staged.files()) {
                Path source = SftpPaths.resolveWithin(staging, file);
                long size = Files.size(source);
                String remote = SftpPaths.childOf(target, file);
                // A second look immediately before the write. The precheck ran over the whole list; between
                // it and this file somebody with the same SFTP account could have replaced the name with a
                // link, and sftp.write follows one. This narrows the window to the lstat/write pair rather
                // than closing it - SFTP v3 has no "write without following" - and the design note says so.
                SftpClient.Attributes current = SftpPaths.existingOrNull(sftp, remote);
                if (current != null && current.isSymbolicLink()) {
                    throw new IllegalArgumentException(
                            remote + " became a symbolic link after the precheck;" + " writing through it is refused");
                }
                try (InputStream in = Files.newInputStream(source);
                        OutputStream out = sftp.write(remote)) {
                    in.transferTo(out);
                }
                uploaded++;
                bytes += size;
            }
        } catch (IOException | RuntimeException failure) {
            throw new AssetFilePartialOperationException(uploaded, failure);
        }
        return new ExtractReport(uploaded, bytes);
    }

    /** The local half-state one extraction creates: the downloaded archive and the expanded tree. */
    private static final class StagedLocals {

        private Path archive;
        private Path staging;
    }

    /** Files and directories an archive legitimately holds, as relative POSIX paths. */
    private record Staged(List<String> files, List<String> directories) {}

    /**
     * Expands the archive into a control-plane staging directory, validating every name before it becomes a
     * local path. Nothing is written to the host until this returns, so a zip-slip or a link refuses the request
     * with no remote half-state.
     */
    private static Staged unpack(Path archive, boolean zip, Path staging, SftpArchiveBudget.Lease lease)
            throws IOException {
        List<String> files = new ArrayList<>();
        Set<String> directories = new LinkedHashSet<>();
        UnpackCounter counter = new UnpackCounter();
        if (zip) {
            // ZipFile, not ZipArchiveInputStream: a zip's Unix mode (and therefore "this entry is a symlink") lives
            // in the central directory at the end of the file, which a streaming reader never sees. The streaming
            // reader reported every entry as a regular file, so the isUnixSymlink check below was unreachable and a
            // link entry was silently written as a small file holding its target path. The archive is already a
            // local temp file, so random access costs nothing but the read we already paid for.
            try (ZipFile archiveFile = ZipFile.builder().setPath(archive).get()) {
                unpackZip(archiveFile, staging, files, directories, counter, lease);
            }
        } else {
            try (InputStream raw = new BufferedInputStream(Files.newInputStream(archive));
                    GzipCompressorInputStream gzip = new GzipCompressorInputStream(raw);
                    TarArchiveInputStream input = new TarArchiveInputStream(gzip)) {
                unpackTarGz(input, staging, files, directories, counter, lease);
            }
        }
        if (counter.entries == 0) {
            // A zip reader answers "no entries" for a file that is not a zip at all, and an empty archive lands
            // nothing; both are far more likely to be the wrong file than a real extraction request.
            throw new IllegalArgumentException("the " + (zip ? "zip" : "tar.gz") + " archive holds no entries");
        }
        return new Staged(List.copyOf(files), List.copyOf(directories));
    }

    private static void unpackZip(
            ZipFile archiveFile,
            Path staging,
            List<String> files,
            Set<String> directories,
            UnpackCounter counter,
            SftpArchiveBudget.Lease lease)
            throws IOException {
        Enumeration<ZipArchiveEntry> declared = archiveFile.getEntries();
        while (declared.hasMoreElements()) {
            ZipArchiveEntry entry = declared.nextElement();
            counter.countEntry();
            if (entry.isUnixSymlink()) {
                throw new IllegalArgumentException(
                        "the archive holds a symbolic link (" + entry.getName() + "); extraction refuses links");
            }
            String name = SftpPaths.safeRelative(entry.getName(), "zip");
            if (name == null) {
                continue;
            }
            if (entry.isDirectory()) {
                addDirectory(staging, name, directories);
            } else {
                try (InputStream entryStream = archiveFile.getInputStream(entry)) {
                    unpackFile(entryStream, staging, name, counter, directories, lease);
                }
                files.add(name);
            }
        }
    }

    private static void unpackTarGz(
            TarArchiveInputStream input,
            Path staging,
            List<String> files,
            Set<String> directories,
            UnpackCounter counter,
            SftpArchiveBudget.Lease lease)
            throws IOException {
        TarArchiveEntry entry;
        while ((entry = input.getNextEntry()) != null) {
            counter.countEntry();
            if (entry.isSymbolicLink()
                    || entry.isLink()
                    || entry.isCharacterDevice()
                    || entry.isBlockDevice()
                    || entry.isFIFO()) {
                throw new IllegalArgumentException("the archive holds a special entry (" + entry.getName()
                        + "); extraction refuses links and devices");
            }
            String name = SftpPaths.safeRelative(entry.getName(), "tar.gz");
            if (name == null) {
                continue;
            }
            if (entry.isDirectory()) {
                addDirectory(staging, name, directories);
            } else if (entry.isFile()) {
                unpackFile(input, staging, name, counter, directories, lease);
                files.add(name);
            } else {
                throw new IllegalArgumentException("the archive holds an unsupported entry (" + entry.getName() + ")");
            }
        }
    }

    private static void addDirectory(Path staging, String name, Set<String> directories) throws IOException {
        directories.add(name);
        SftpPaths.registerParents(name, directories);
        Files.createDirectories(SftpPaths.resolveWithin(staging, name));
    }

    private static void unpackFile(
            InputStream input,
            Path staging,
            String name,
            UnpackCounter counter,
            Set<String> directories,
            SftpArchiveBudget.Lease lease)
            throws IOException {
        SftpPaths.registerParents(name, directories);
        Path target = SftpPaths.resolveWithin(staging, name);
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        byte[] buffer = new byte[SftpIo.BUFFER_BYTES];
        try (OutputStream out = Files.newOutputStream(target)) {
            int read;
            while ((read = input.read(buffer)) > 0) {
                counter.addBytes(read);
                lease.add(read);
                out.write(buffer, 0, read);
            }
        }
    }

    /** Entry and expanded-byte budget for one archive; both bounds refuse before the next byte is written. */
    private static final class UnpackCounter {

        private int entries;
        private long bytes;

        private void countEntry() {
            int next = entries + 1;
            if (next > AssetFileGateway.MAX_ARCHIVE_ENTRIES) {
                throw new IllegalArgumentException(
                        "the archive holds more than " + AssetFileGateway.MAX_ARCHIVE_ENTRIES + " entries");
            }
            entries = next;
        }

        private void addBytes(long read) {
            bytes += read;
            if (bytes > AssetFileGateway.MAX_EXTRACTED_BYTES) {
                throw new IllegalArgumentException(
                        "the archive expands past " + AssetFileGateway.MAX_EXTRACTED_BYTES + " bytes");
            }
        }
    }

    private static void precheckRemote(SftpClient sftp, String target, Staged staged, boolean replace)
            throws IOException {
        for (String directory : staged.directories()) {
            String remote = SftpPaths.childOf(target, directory);
            requireReplaceable(remote, SftpPaths.existingOrNull(sftp, remote), replace, true);
        }
        for (String file : staged.files()) {
            String remote = SftpPaths.childOf(target, file);
            requireReplaceable(remote, SftpPaths.existingOrNull(sftp, remote), replace, false);
        }
    }

    private static void requireReplaceable(
            String remote, SftpClient.Attributes existing, boolean replace, boolean directory) {
        if (existing == null) {
            return;
        }
        if (!replace) {
            throw new AssetFileConflictException(remote + " already exists; ask to replace it");
        }
        if (existing.isSymbolicLink() || (directory ? !existing.isDirectory() : existing.isDirectory())) {
            throw new IllegalArgumentException(
                    remote + (directory ? " is not a directory to merge" : " is not a regular file to replace"));
        }
    }

    /**
     * Creates a path one level at a time, from the highest missing ancestor down. Iterative rather than
     * recursive: the depth comes from a caller-supplied target or an archive name, and a path deep enough to
     * overflow the stack would be an {@code Error} the {@code catch (IOException)} above cannot see.
     */
    private static void ensureRemoteDirectory(SftpClient sftp, String path) throws IOException {
        if (path == null || "/".equals(path)) {
            return;
        }
        Deque<String> missing = new ArrayDeque<>();
        String current = path;
        while (current != null && !"/".equals(current)) {
            SftpClient.Attributes existing = SftpPaths.existingOrNull(sftp, current);
            if (existing != null) {
                if (existing.isSymbolicLink() || !existing.isDirectory()) {
                    throw new IllegalArgumentException(current + " is not a directory");
                }
                break;
            }
            missing.push(current);
            current = AssetPath.parentOf(current);
        }
        while (!missing.isEmpty()) {
            sftp.mkdir(missing.pop());
        }
    }
}
