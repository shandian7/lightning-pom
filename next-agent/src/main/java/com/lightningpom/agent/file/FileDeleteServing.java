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
import com.lightningpom.protocol.FileDeleteRequest;
import com.lightningpom.protocol.FileDeleteResult;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.session.transfer.FileAbsentException;
import com.lightningpom.session.transfer.FileRejectedException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The agent's side of a deletion: one request names a file inside a root, and one result says it is gone.
 *
 * <p>Nothing here decides what is a legal path. That question has exactly one answer in this codebase, in
 * {@link FileRoots}, and the delete direction asks it the same way the other two do - the agent resolves a
 * relative path against a root the operator configured, never a path the peer supplied whole.
 *
 * <p>The work is one unlink, so it does not need the pacing the transfer directions have. It is still
 * handed to a worker thread rather than run on the socket reader: a root that sits on a network filesystem
 * can take a while to answer, and the reader that stalls is the reader that stops delivering heartbeats.
 */
public final class FileDeleteServing {

    private final FileRoots roots;

    public FileDeleteServing(FileRoots roots) {
        this.roots = roots;
    }

    public boolean canDeleteFiles() {
        return roots.enabled();
    }

    /**
     * Handles one frame addressed to the delete role; anything else is left to whoever asked.
     */
    public void handle(MsgType type, Object body, TransferSink sink) {
        if (type != MsgType.FILE_DELETE_REQUEST) {
            return;
        }
        FileDeleteRequest request = (FileDeleteRequest) body;
        if (!roots.enabled()) {
            sink.send(
                    MsgType.FILE_DELETE_RESULT,
                    FileDeleteResult.refused(
                            request.transferId(),
                            ErrorCode.NOT_SUPPORTED,
                            "this agent has no file roots configured, so file deletion is off"));
            return;
        }
        Path file;
        try {
            file = roots.resolveForDelete(request.rootId(), request.relativePath());
        } catch (FileRejectedException refused) {
            // "Nothing there" is its own code so a caller can tell a file that is already gone from a path
            // this agent refuses; the rest are one answer, because the file is still there either way.
            ErrorCode code =
                    refused instanceof FileAbsentException ? ErrorCode.NO_SUCH_FILE : ErrorCode.INVALID_REQUEST;
            sink.send(
                    MsgType.FILE_DELETE_RESULT,
                    FileDeleteResult.refused(request.transferId(), code, refused.getMessage()));
            return;
        }
        try {
            Files.delete(file);
            sink.send(MsgType.FILE_DELETE_RESULT, FileDeleteResult.deleted(request.transferId()));
        } catch (IOException failed) {
            sink.send(
                    MsgType.FILE_DELETE_RESULT,
                    FileDeleteResult.refused(
                            request.transferId(),
                            ErrorCode.INTERNAL,
                            "the file could not be removed: " + failed.getMessage()));
        }
    }
}
