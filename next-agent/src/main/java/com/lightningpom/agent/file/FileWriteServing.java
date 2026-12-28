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
import com.lightningpom.protocol.FileWriteRequest;
import com.lightningpom.protocol.FileWriteResult;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.session.transfer.FileAbsentException;
import com.lightningpom.session.transfer.FileRejectedException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The agent's write face: text replacement, one directory, rename, delete and chmod. Every path goes
 * through {@link FileRoots}; there is no shell and no arbitrary executable. A text replacement writes a temp
 * file in the same directory and moves it over the target, keeping the previous bytes in the agent's backup
 * directory first when the target already existed.
 */
public final class FileWriteServing {

    private final FileRoots roots;
    private final Path backupRoot;

    public FileWriteServing(FileRoots roots, Path backupRoot) {
        this.roots = roots;
        this.backupRoot = backupRoot;
    }

    public boolean canWrite() {
        return roots.enabled();
    }

    public void handle(FileWriteRequest request, TransferSink sink) {
        FileWriteResult result;
        try {
            result = switch (request.action()) {
                case WRITE_TEXT -> writeText(request);
                case MKDIR -> mkdir(request);
                case RENAME -> rename(request);
                case DELETE -> delete(request);
                case CHMOD -> chmod(request);
            };
        } catch (FileAbsentException absent) {
            result = FileWriteResult.refused(request.requestId(), ErrorCode.NO_SUCH_FILE, message(absent));
        } catch (FileRejectedException refused) {
            result = FileWriteResult.refused(request.requestId(), ErrorCode.INVALID_REQUEST, message(refused));
        } catch (IOException | UnsupportedOperationException failed) {
            result = FileWriteResult.refused(request.requestId(), ErrorCode.INTERNAL, message(failed));
        }
        sink.send(MsgType.FILE_WRITE_RESULT, result);
    }

    private FileWriteResult writeText(FileWriteRequest request) throws IOException {
        byte[] content = request.content().getBytes(StandardCharsets.UTF_8);
        Path target = roots.resolveForWrite(request.rootId(), request.path(), content.length);
        String backup = backup(target);
        Path parent = Objects.requireNonNull(target.toAbsolutePath().getParent(), "write target has no parent");
        Path temp = Files.createTempFile(parent, ".lightningpom-write-", ".tmp");
        try {
            Files.write(temp, content);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failed) {
            Files.deleteIfExists(temp);
            throw failed;
        }
        return FileWriteResult.ok(request.requestId(), backup);
    }

    private FileWriteResult mkdir(FileWriteRequest request) throws IOException {
        Path target = roots.resolveForWrite(request.rootId(), request.path(), 0);
        Files.createDirectory(target);
        return FileWriteResult.ok(request.requestId(), null);
    }

    private FileWriteResult rename(FileWriteRequest request) throws IOException {
        Path source = roots.resolveForRead(request.rootId(), request.path());
        Path target = roots.resolveForWrite(request.rootId(), request.targetPath(), 0);
        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        return FileWriteResult.ok(request.requestId(), null);
    }

    private FileWriteResult delete(FileWriteRequest request) throws IOException {
        Path target = roots.resolveForDelete(request.rootId(), request.path());
        Files.delete(target);
        return FileWriteResult.ok(request.requestId(), null);
    }

    private FileWriteResult chmod(FileWriteRequest request) throws IOException {
        Path target = roots.resolveForRead(request.rootId(), request.path());
        Set<PosixFilePermission> permissions = posix(request.mode());
        Files.setPosixFilePermissions(target, permissions);
        return FileWriteResult.ok(request.requestId(), null);
    }

    /** Copy the bytes being replaced into the backup directory; the answer never leaks the local path. */
    private String backup(Path target) throws IOException {
        if (!Files.isRegularFile(target)) {
            return null;
        }
        Files.createDirectories(backupRoot);
        String id = UUID.randomUUID() + "-" + target.getFileName();
        Files.copy(target, backupRoot.resolve(id), StandardCopyOption.REPLACE_EXISTING);
        return id;
    }

    private static Set<PosixFilePermission> posix(String mode) {
        String digits = mode.length() == 4 ? mode.substring(1) : mode;
        Set<PosixFilePermission> permissions = new HashSet<>();
        PosixFilePermission[] bits = {
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE,
            PosixFilePermission.GROUP_READ,
            PosixFilePermission.GROUP_WRITE,
            PosixFilePermission.GROUP_EXECUTE,
            PosixFilePermission.OTHERS_READ,
            PosixFilePermission.OTHERS_WRITE,
            PosixFilePermission.OTHERS_EXECUTE
        };
        int value = Integer.parseInt(digits, 8);
        for (int index = 0; index < bits.length; index++) {
            if ((value & (1 << (bits.length - 1 - index))) != 0) {
                permissions.add(bits[index]);
            }
        }
        return permissions;
    }

    private static String message(Throwable failure) {
        String text = failure.getMessage();
        if (text == null || text.isBlank()) {
            text = failure.getClass().getSimpleName();
        }
        return text.length() <= FileWriteResult.MAX_REASON_CHARS
                ? text
                : text.substring(0, FileWriteResult.MAX_REASON_CHARS);
    }
}
