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
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.sshd.sftp.client.SftpClient;

/**
 * The compression half of the file manager: read the selected remote entries into a local staging tree, write one
 * zip, and upload it through the same temporary-then-rename path an ordinary upload uses.
 *
 * <p>The extractor's name rules are applied here as well, for the same reason read in the other direction: a name
 * this platform refuses on the way in must not be packed on the way out, or the platform could produce an archive
 * it cannot read back. The product is also held under the extractor's own door ({@link AssetFileGateway#MAX_ARCHIVE_BYTES}),
 * so "this platform can read what it wrote" is an invariant of the pair rather than a wish.
 */
final class SftpArchiveCompressor {

    private final SftpSessionPool sessions;
    private final SftpArchiveBudget budget;

    SftpArchiveCompressor(SftpSessionPool sessions, SftpArchiveBudget budget) {
        this.sessions = sessions;
        this.budget = budget;
    }

    Written compress(
            Asset asset, AssetCredentials credentials, List<String> paths, String targetPath, boolean replace) {
        SftpArchiveBudget.Lease lease = budget.begin("compress");
        try {
            return compressWithin(asset, credentials, paths, targetPath, replace, lease);
        } finally {
            lease.close();
        }
    }

    private Written compressWithin(
            Asset asset,
            AssetCredentials credentials,
            List<String> paths,
            String targetPath,
            boolean replace,
            SftpArchiveBudget.Lease lease) {
        CompressPlan plan = plan(targetPath, paths);
        CompressLocals locals = new CompressLocals();
        try {
            return sessions.run(asset, credentials, plan.target(), sftp -> {
                SftpPaths.requireExistingDirectory(sftp, plan.base());
                requireReplaceableIfPresent(sftp, plan.target(), replace);
                locals.staging = Files.createTempDirectory("lightningpom-compress-");
                locals.archive = Files.createTempFile("lightningpom-compress-", ".zip");
                SftpArchiveBudget.Budget stagingBudget = new SftpArchiveBudget.Budget();
                List<String> files = new ArrayList<>();
                Set<String> directories = new LinkedHashSet<>();
                for (String path : plan.selected()) {
                    stageEntry(sftp, path, plan.basePrefix(), locals.staging, stagingBudget, lease, files, directories);
                }
                // Implied parents are entries in the zip too, so the read-back ceiling counts them as well.
                if (files.size() + directories.size() > AssetFileGateway.MAX_ARCHIVE_ENTRIES) {
                    throw new IllegalArgumentException("the selection would hold more than "
                            + AssetFileGateway.MAX_ARCHIVE_ENTRIES
                            + " entries once its parent directories are written");
                }
                writeZip(locals.archive, locals.staging, files, directories);
                long archiveBytes = Files.size(locals.archive);
                lease.add(archiveBytes);
                requireReadableProductSize(plan.target(), archiveBytes);
                return SftpFileWriter.writeAtomically(sftp, plan.target(), locals.archive);
            });
        } finally {
            SftpIo.discard(locals.archive);
            SftpIo.discardTree(locals.staging);
        }
    }

    private record CompressPlan(String target, String base, String basePrefix, Set<String> selected) {}

    private static CompressPlan plan(String targetPath, List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            throw new IllegalArgumentException("select at least one file or directory to compress");
        }
        String target = AssetPath.normalize(targetPath);
        if (!target.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            throw new IllegalArgumentException(target + " must end in .zip; tar.gz creation is a later slice");
        }
        String base = AssetPath.parentOf(target);
        String basePrefix = "/".equals(base) ? "/" : base + "/";
        Set<String> selected = new LinkedHashSet<>();
        for (String raw : paths) {
            selected.add(validateSelection(raw, target, base, basePrefix));
        }
        return new CompressPlan(target, base, basePrefix, selected);
    }

    private static String validateSelection(String raw, String target, String base, String basePrefix) {
        String path = AssetPath.normalize(raw);
        if ("/".equals(path)) {
            throw new IllegalArgumentException("the root directory cannot be compressed");
        }
        // The base rule below already refuses an ancestor of the target; this equality case is the one it
        // cannot see, because the archive and the selection would be the same path.
        if (target.equals(path)) {
            throw new IllegalArgumentException(path + " is the archive itself");
        }
        if (!path.startsWith(basePrefix)) {
            throw new IllegalArgumentException(
                    path + " is outside " + base + ", so it has no name inside" + " the archive");
        }
        return path;
    }

    private static void requireReplaceableIfPresent(SftpClient sftp, String target, boolean replace)
            throws IOException {
        SftpClient.Attributes existing = SftpPaths.existingOrNull(sftp, target);
        if (existing == null) {
            return;
        }
        if (!replace) {
            throw new AssetFileConflictException(target + " already exists; ask to replace it");
        }
        if (existing.isSymbolicLink() || existing.isDirectory()) {
            throw new IllegalArgumentException(target + " is not a regular file to replace");
        }
    }

    private static void requireReadableProductSize(String target, long archiveBytes) {
        if (archiveBytes > AssetFileGateway.MAX_ARCHIVE_BYTES) {
            // The invariant is "this platform can read back what it wrote": extraction refuses an archive
            // over 64 MiB at the door, so a larger product would be a file the file manager itself cannot
            // open. Refusing before the remote write keeps the promise and leaves no half state.
            throw new IllegalArgumentException(target + " would be " + archiveBytes
                    + " bytes; one extraction" + " accepts at most "
                    + AssetFileGateway.MAX_ARCHIVE_BYTES + ", so this archive could not be read back");
        }
    }

    /** The local staging tree and product one compression creates; cleaned in the request's finally. */
    private static final class CompressLocals {

        private Path archive;
        private Path staging;
    }

    private static void stageEntry(
            SftpClient sftp,
            String remote,
            String basePrefix,
            Path staging,
            SftpArchiveBudget.Budget budget,
            SftpArchiveBudget.Lease lease,
            List<String> files,
            Set<String> directories)
            throws IOException {
        SftpClient.Attributes attributes = sftp.lstat(remote);
        if (attributes.isSymbolicLink()) {
            throw new IllegalArgumentException(remote + " is a symbolic link; following links is not enabled");
        }
        // The same name rules the extractor applies, for the same reason read in the other direction: a name this
        // platform refuses on the way in must not be packed on the way out, or the archive cannot be read back.
        // A backslash, a colon, NUL or a line break is where those two rules meet.
        String relative = SftpPaths.safeRelative(remote.substring(basePrefix.length()), "zip");
        if (relative == null) {
            throw new IllegalArgumentException(remote + " has no name inside the archive");
        }
        budget.entry();
        if (attributes.isDirectory()) {
            directories.add(relative);
            SftpPaths.registerParents(relative, directories);
            Files.createDirectories(SftpPaths.resolveWithin(staging, relative));
            for (SftpClient.DirEntry child : sftp.readDir(remote)) {
                String name = child.getFilename();
                if (name == null || ".".equals(name) || "..".equals(name) || name.indexOf('/') >= 0) {
                    continue;
                }
                stageEntry(
                        sftp, SftpPaths.childOf(remote, name), basePrefix, staging, budget, lease, files, directories);
            }
            return;
        }
        if (!attributes.isRegularFile()) {
            throw new IllegalArgumentException(remote + " is not a file or directory");
        }
        SftpPaths.registerParents(relative, directories);
        Path local = SftpPaths.resolveWithin(staging, relative);
        Files.createDirectories(Objects.requireNonNull(local.getParent(), "staged entry has no parent"));
        byte[] buffer = new byte[SftpIo.BUFFER_BYTES];
        try (InputStream in = sftp.read(remote);
                OutputStream out = Files.newOutputStream(local)) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                budget.bytes(read);
                lease.add(read);
                out.write(buffer, 0, read);
            }
        }
        files.add(relative);
    }

    private static void writeZip(Path archive, Path staging, List<String> files, Set<String> directories)
            throws IOException {
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(archive.toFile())) {
            List<String> ordered = new ArrayList<>(directories);
            ordered.sort(Comparator.naturalOrder());
            for (String directory : ordered) {
                zip.putArchiveEntry(new ZipArchiveEntry(directory + "/"));
                zip.closeArchiveEntry();
            }
            byte[] buffer = new byte[SftpIo.BUFFER_BYTES];
            for (String file : files) {
                Path source = SftpPaths.resolveWithin(staging, file);
                ZipArchiveEntry entry = new ZipArchiveEntry(file);
                entry.setSize(Files.size(source));
                zip.putArchiveEntry(entry);
                try (InputStream in = Files.newInputStream(source)) {
                    int read;
                    while ((read = in.read(buffer)) > 0) {
                        zip.write(buffer, 0, read);
                    }
                }
                zip.closeArchiveEntry();
            }
        }
    }
}
