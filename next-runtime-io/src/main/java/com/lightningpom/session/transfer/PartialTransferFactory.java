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
package com.lightningpom.session.transfer;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.BitSet;

/** Start, resume and open factories extracted from {@link PartialTransfer}. */
final class PartialTransferFactory {

    private PartialTransferFactory() {}

    // PMD.CloseResource: on success the channel is owned by the returned PartialTransfer; on failure
    // transfer.close()/channel.close() releases it before the partial is removed.
    @SuppressWarnings("PMD.CloseResource")
    static PartialTransfer start(
            Path workspace,
            String transferId,
            Path target,
            long sizeBytes,
            String fileSha256,
            int chunkBytes,
            Instant expiresAt,
            boolean replaceExisting)
            throws IOException {
        Files.createDirectories(workspace);
        Path partial = workspace.resolve(transferId + ".partial");
        if (Files.exists(partial)) {
            throw new FileRejectedException("a partial file is already open for transfer " + transferId);
        }
        PartialTransferSidecar.validate(transferId, sizeBytes, fileSha256, chunkBytes, expiresAt);

        FileChannel channel = FileChannel.open(partial, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try {
            PartialTransfer transfer = new PartialTransfer(
                    workspace,
                    target,
                    new PartialTransferSidecar.State(
                            transferId,
                            target.toString(),
                            sizeBytes,
                            fileSha256,
                            chunkBytes,
                            expiresAt,
                            replaceExisting,
                            new BitSet()),
                    channel);
            try {
                channel.truncate(sizeBytes);
                transfer.writeSidecar();
            } catch (IOException | RuntimeException e) {
                transfer.close();
                Files.deleteIfExists(partial);
                throw e;
            }
            return transfer;
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    static PartialTransfer resume(
            Path workspace,
            String transferId,
            Path target,
            long sizeBytes,
            String fileSha256,
            int chunkBytes,
            Instant expiresAt,
            boolean replaceExisting)
            throws IOException {
        Path sidecar = workspace.resolve(transferId + ".meta");
        if (!Files.isRegularFile(sidecar)) {
            throw new FileRejectedException("nothing to resume for transfer " + transferId);
        }
        PartialTransferSidecar.State state = PartialTransferSidecar.read(sidecar);
        if (!state.matches(transferId, target, sizeBytes, fileSha256, chunkBytes)) {
            throw new FileRejectedException("transfer " + transferId + " already exists here carrying a"
                    + " different file; its id cannot be reused for other bytes");
        }
        // The sidecar is the authority on this transfer's own terms. The caller's expiresAt and
        // replaceExisting are untrusted inputs on a resume: accepting them would let a peer extend its
        // deadline indefinitely or turn a create-only transfer into one that overwrites the target.
        // validate also refuses a sidecar whose original deadline has already passed.
        PartialTransferSidecar.validate(transferId, sizeBytes, fileSha256, chunkBytes, state.expiresAt());
        Path partial = workspace.resolve(transferId + ".partial");
        if (!Files.isRegularFile(partial)) {
            throw new FileRejectedException("the partial file behind transfer " + transferId + " is gone");
        }
        FileChannel channel = FileChannel.open(partial, StandardOpenOption.WRITE);
        return new PartialTransfer(workspace, target, state, channel);
    }

    static PartialTransfer open(
            Path workspace,
            String transferId,
            Path target,
            long sizeBytes,
            String fileSha256,
            int chunkBytes,
            Instant expiresAt,
            boolean replaceExisting)
            throws IOException {
        if (Files.isRegularFile(workspace.resolve(transferId + ".meta"))) {
            return resume(workspace, transferId, target, sizeBytes, fileSha256, chunkBytes, expiresAt, replaceExisting);
        }
        return start(workspace, transferId, target, sizeBytes, fileSha256, chunkBytes, expiresAt, replaceExisting);
    }
}
