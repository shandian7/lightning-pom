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
package com.lightningpom.asset.core.asset;

import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/**
 * The read half of file management on an SSH asset, over SFTP.
 *
 * <p>The port takes the sealed asset and the opened credentials rather than a live connection so a use case
 * never learns that SFTP exists: the adapter opens one connection per call and closes it, the lifecycle the
 * probe and the terminal already have. Compression and extraction reuse one connection inside one call; an
 * HTTP request never holds one open between calls.
 *
 * <p>Symbolic links are reported and acted on as links, never followed: {@link #readText} and
 * {@link #download} refuse one instead of quietly reading what it points at, so "the listing shows a link"
 * and "the editor changed the file behind it" cannot be the same operation.
 *
 * <p>The text ceiling is a property of this port, not a parameter, because two callers with two ceilings would
 * soon disagree about what "editable" means in the listing and in the editor.
 */
public interface AssetFileGateway {

    /** 1 MiB: larger files download, they do not open in an editor. */
    int MAX_TEXT_BYTES = 1024 * 1024;

    /** 64 MiB, the largest archive one synchronous extraction accepts. */
    long MAX_ARCHIVE_BYTES = 64L * 1024 * 1024;

    /** 512 MiB of extracted bytes, the zip-bomb ceiling. */
    long MAX_EXTRACTED_BYTES = 512L * 1024 * 1024;

    /** 10,000 archive entries, the small-file-bomb ceiling. */
    int MAX_ARCHIVE_ENTRIES = 10_000;

    /**
     * 64 levels of nested path inside one archive. A deeper tree is refused rather than recursed through: the
     * extractor and the compressor both walk names, and an unbounded walk is a stack overflow, an {@code Error}
     * no {@code catch (IOException)} sees.
     */
    int MAX_ARCHIVE_DEPTH = 64;

    /** 512 MiB of selected bytes for one synchronous compression. */
    long MAX_COMPRESS_BYTES = 512L * 1024 * 1024;

    /**
     * Two archive operations at a time. One extraction can peak at an archive copy plus 512 MiB of staging; a
     * third concurrent request would turn a file manager into a way to exhaust the control plane's temporary
     * disk. A constructor value, so a deployment can lower it without a code change.
     */
    int DEFAULT_MAX_CONCURRENT_ARCHIVES = 2;

    /** 1 GiB of staged archive bytes across all requests, the shared ceiling the per-request limits sit under. */
    long DEFAULT_STAGING_BYTES = 1024L * 1024 * 1024;

    /**
     * @param path a normalised absolute path (see {@link AssetPath#normalize(String)})
     * @throws AssetFileNotFoundException when the directory does not exist
     * @throws AssetFileAccessDeniedException when the remote account may not read it
     * @throws IllegalArgumentException when the path is not a readable directory
     */
    Listing list(Asset asset, AssetCredentials credentials, String path);

    /**
     * @throws IllegalArgumentException when the target is a link, is not a regular file, exceeds
     *         {@link #MAX_TEXT_BYTES}, holds NUL, or is not valid UTF-8
     */
    TextFile readText(Asset asset, AssetCredentials credentials, String path);

    /**
     * Copies the whole file to {@code destination}, measuring it in the same pass.
     *
     * @throws IllegalArgumentException when the target is a link or is not a regular file
     */
    Downloaded download(Asset asset, AssetCredentials credentials, String path, Path destination);

    /**
     * Replaces an existing text file, under the digest the editor last read.
     *
     * <p>The write lands in a temporary file beside the target and is renamed over it, so a connection that
     * dies mid-write leaves the old body in place. The rename is not a guarantee of atomicity on every SFTP
     * server, which is why the contract calls this optimistic rather than transactional.
     *
     * @throws AssetFileConflictException when the current body's digest is not {@code expectedSha256}
     * @throws AssetFileNotFoundException when the target does not exist
     * @throws IllegalArgumentException when the target is a link, is not a regular file, the content exceeds
     *         {@link #MAX_TEXT_BYTES}, or {@code expectedSha256} is not a SHA-256 hex digest
     */
    Written writeText(Asset asset, AssetCredentials credentials, String path, String content, String expectedSha256);

    /**
     * Copies a control-plane file onto the asset.
     *
     * @param source a temporary file the caller owns; the adapter only reads it
     * @throws AssetFileConflictException when the target exists and {@code replace} is false
     * @throws IllegalArgumentException when the target is a link or a directory
     */
    Written upload(Asset asset, AssetCredentials credentials, String path, Path source, boolean replace);

    /**
     * Creates one directory; the parent must already exist.
     *
     * @throws AssetFileConflictException when the target already exists
     * @throws AssetFileNotFoundException when the parent does not exist
     */
    void mkdir(Asset asset, AssetCredentials credentials, String path);

    /**
     * Renames one entry inside its own directory. A symbolic link is renamed as a link.
     *
     * @param newName a bare name, not a path
     * @throws AssetFileConflictException when the new name already exists
     */
    void rename(Asset asset, AssetCredentials credentials, String path, String newName);

    /**
     * Replaces one entry's permission bits.
     *
     * <p>{@code mode} is the permission value the operator typed, widened by the caller into the range
     * 0000-0777: setuid, setgid and sticky are outside the accepted range by construction, because the old
     * product offered the same three digits and widening it would be a new cryptographic decision rather than a
     * file-manager one. A listing <em>reports</em> the special bits (a 4755 binary reads as {@code 4755}), so the
     * operator can see that writing {@code 0755} back would drop them; this route refuses the four-digit special
     * value instead of accepting it and silently clearing the bits.
     *
     * <p>A symbolic link is refused rather than chmod-ed. SFTP v3 has no lchmod, so a SETSTAT on a link asks
     * the server to change whatever it points at; refusing keeps the port's rule that a link is shown and
     * never followed, at the price of saying so instead of silently doing it.
     *
     * @throws IllegalArgumentException when {@code mode} is outside 0000-0777, the path is {@code /}, or the
     *         entry is a symbolic link
     * @throws AssetFileNotFoundException when the entry does not exist
     */
    void chmod(Asset asset, AssetCredentials credentials, String path, int mode);

    /**
     * Removes one entry. A directory needs {@code recursive}, and its children are removed without following
     * symbolic links: a link inside the tree is unlinked, never traversed.
     *
     * @throws IllegalArgumentException when the path is {@code /}, or a directory without {@code recursive}
     */
    void delete(Asset asset, AssetCredentials credentials, String path, boolean recursive);

    /**
     * Extracts an archive into an existing remote directory.
     *
     * <p>Only {@code .zip}, {@code .tar.gz} and {@code .tgz} are accepted. Entry names are normalized as
     * relative POSIX paths: an absolute name, a {@code ..} segment, a symbolic link or any other special entry
     * refuses the whole operation instead of being skipped, because "some of the archive landed" is a state no
     * caller asked for. The archive itself is capped at {@link #MAX_ARCHIVE_BYTES}, the extracted bytes at
     * {@link #MAX_EXTRACTED_BYTES} and the entry count at {@link #MAX_ARCHIVE_ENTRIES}.
     *
     * <p>With {@code replace=false} every destination is checked before the first upload, so a conflict refuses
     * the whole request without leaving a half-extracted tree. With {@code replace=true} files are overwritten
     * and directories merged; a file where a directory is needed (or the reverse) is still refused.
     *
     * @param archivePath a normalised absolute path to a regular archive file
     * @param targetPath a normalised absolute path to an existing directory
     * @throws AssetFileConflictException when a destination exists and {@code replace} is false
     * @throws AssetFilePartialOperationException when uploading began and a later entry failed; the completed
     *         file count is carried for the audit detail
     */
    ExtractReport extract(
            Asset asset, AssetCredentials credentials, String archivePath, String targetPath, boolean replace);

    /**
     * Builds one {@code .zip} from selected remote entries and uploads it under {@code targetPath}.
     *
     * <p>Every selected path must be the target archive itself or live under the archive's parent directory;
     * that is what gives each entry a name inside the zip. A selection that contains the archive's own path, a
     * symbolic link or a special file refuses the whole request. The staged bytes are capped at
     * {@link #MAX_COMPRESS_BYTES}.
     *
     * @param paths absolute paths to files and directories; at least one is required, duplicates are ignored
     * @param targetPath the archive to create; it must end in {@code .zip}, and with {@code replace=false} it
     *        must not exist
     */
    Written compress(Asset asset, AssetCredentials credentials, List<String> paths, String targetPath, boolean replace);

    /** One directory, its entries already normalised and sorted directories-first then by name. */
    record Listing(String path, String parent, List<Entry> entries) {

        public Listing {
            entries = List.copyOf(entries);
        }
    }

    /**
     * One listed name. {@code link} carries the target text for {@code type=LINK} and is null otherwise; it is
     * shown, never followed. {@code owner}/{@code group} are whatever the SFTP server reported and may be null.
     */
    record Entry(
            String name,
            String type,
            long size,
            Instant mtime,
            String mode,
            String owner,
            String group,
            String link,
            boolean editable) {}

    /** A text file the editor may show, already decoded and digested. */
    record TextFile(
            String path,
            String content,
            String sha256,
            long size,
            String mode,
            Instant mtime,
            String owner,
            String group) {}

    /** What a download moved, measured while it was moving. */
    record Downloaded(long size, String sha256) {}

    /** What a write left behind: the normalised path, the byte count and the digest of what is now there. */
    record Written(String path, long size, String sha256) {}

    /** What an extraction landed: files uploaded and the bytes they carried; directories are not counted. */
    record ExtractReport(int files, long bytes) {}
}
