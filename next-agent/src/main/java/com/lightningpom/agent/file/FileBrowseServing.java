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

import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileEntry;
import com.lightningpom.protocol.FileManageRequest;
import com.lightningpom.protocol.FileManageResult;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.session.transfer.FileAbsentException;
import com.lightningpom.session.transfer.FileRejectedException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * The agent's read-only file face: name the roots, list a directory, read a bounded text preview.
 *
 * <p>Every path goes through {@link FileRoots}; this class never resolves one itself. A listing is a snapshot,
 * not a stream: the operator gets at most {@link FileManageRequest#MAX_LIST_ENTRIES} names and a text preview
 * of at most {@link FileManageRequest#MAX_TEXT_BYTES} bytes. A file that is not UTF-8 is answered with
 * {@code binary=true} and no text, because a preview that guessed would show mojibake as if it were content.
 *
 * <p>A directory longer than the window is answered with {@code truncated=true}, so a listing that stopped
 * early says so instead of reading as the whole directory.
 *
 * <p>There is no write path here. The frame family is read-only by construction; the separate write
 * slice and must not reuse this class by adding an action it does not have.
 */
public final class FileBrowseServing {

    private final FileRoots roots;

    public FileBrowseServing(FileRoots roots) {
        this.roots = roots;
    }

    public boolean canServeFiles() {
        return roots.enabled();
    }

    /** Handles one request. Anything else is not this class's; the dispatcher routes by frame type first. */
    public void handle(FileManageRequest request, TransferSink sink) {
        FileManageResult result;
        try {
            result = switch (request.action()) {
                case ROOTS -> roots(request);
                case LIST -> list(request);
                case READ_TEXT -> readText(request);
            };
        } catch (FileAbsentException absent) {
            result = FileManageResult.refused(request.requestId(), ErrorCode.NO_SUCH_FILE, message(absent));
        } catch (FileRejectedException refused) {
            result = FileManageResult.refused(request.requestId(), ErrorCode.INVALID_REQUEST, message(refused));
        } catch (IOException failed) {
            result = FileManageResult.refused(request.requestId(), ErrorCode.INTERNAL, message(failed));
        } catch (RuntimeException failed) {
            result = FileManageResult.refused(request.requestId(), ErrorCode.INTERNAL, message(failed));
        }
        sink.send(MsgType.FILE_MANAGE_RESULT, result);
    }

    private FileManageResult roots(FileManageRequest request) {
        List<FileEntry> entries = roots.rootIds().stream().map(FileEntry::root).toList();
        return FileManageResult.accepted(request.requestId(), entries, null, entries.size(), false, false);
    }

    private FileManageResult list(FileManageRequest request) throws IOException {
        Path directory = roots.resolveForBrowse(request.rootId(), request.relativePath());
        int limit = Math.min(request.limit(), FileManageRequest.MAX_LIST_ENTRIES);
        List<FileEntry> entries = new ArrayList<>();
        boolean truncated = false;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path child : stream) {
                if (entries.size() >= limit) {
                    // One more name is enough to know the directory is longer than the window, and that
                    // fact is the caller's to be told: a listing that stopped early without saying so
                    // reads as the whole directory, which it is not.
                    truncated = true;
                    break;
                }
                BasicFileAttributes attributes =
                        Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                Path namePath = child.getFileName();
                String name = namePath == null ? "" : namePath.toString();
                entries.add(new FileEntry(
                        name,
                        relative(request.relativePath(), name),
                        attributes.isDirectory(),
                        attributes.isDirectory() ? 0 : attributes.size(),
                        attributes.lastModifiedTime().toMillis()));
            }
        }
        entries.sort(Comparator.comparing(FileEntry::directory).reversed().thenComparing(FileEntry::name));
        return FileManageResult.accepted(request.requestId(), entries, null, entries.size(), truncated, false);
    }

    private FileManageResult readText(FileManageRequest request) throws IOException {
        Path file = roots.resolveForRead(request.rootId(), request.relativePath());
        long size = Files.size(file);
        int limit = Math.min(request.limit(), FileManageRequest.MAX_TEXT_BYTES);
        byte[] bytes;
        try (InputStream input = Files.newInputStream(file)) {
            input.skipNBytes(Math.min(request.offset(), size));
            bytes = input.readNBytes(limit + 1);
        }
        boolean truncated = request.offset() + bytes.length < size || bytes.length > limit;
        int length = Math.min(bytes.length, limit);
        byte[] visible = length == bytes.length ? bytes : Arrays.copyOf(bytes, length);
        if (isBinary(visible)) {
            return FileManageResult.accepted(request.requestId(), List.of(), null, size, truncated, true);
        }
        String text;
        try {
            text = StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(visible))
                    .toString();
        } catch (CharacterCodingException _) {
            return FileManageResult.accepted(request.requestId(), List.of(), null, size, truncated, true);
        }
        return FileManageResult.accepted(request.requestId(), List.of(), text, size, truncated, false);
    }

    /**
     * NUL is the cheap binary signal; a valid UTF-8 file that contains one is still not a text file an
     * operator should edit. A file of an unknown encoding is caught by the decoder and reported as binary.
     */
    private static boolean isBinary(byte[] bytes) {
        for (byte value : bytes) {
            if (value == 0) {
                return true;
            }
        }
        return false;
    }

    private static String relative(String parent, String name) {
        if (parent == null || parent.isBlank() || ".".equals(parent)) {
            return name;
        }
        return parent.endsWith("/") ? parent + name : parent + "/" + name;
    }

    private static String message(Throwable failure) {
        String text = failure.getMessage();
        if (text == null || text.isBlank()) {
            text = failure.getClass().getSimpleName();
        }
        return text.length() <= FileManageResult.MAX_REASON_CHARS
                ? text
                : text.substring(0, FileManageResult.MAX_REASON_CHARS);
    }
}
