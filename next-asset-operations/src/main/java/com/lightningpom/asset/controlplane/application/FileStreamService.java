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
package com.lightningpom.asset.controlplane.application;

import com.lightningpom.asset.controlplane.transfer.TransferSpool;
import com.lightningpom.asset.core.asset.AssetFileGateway;
import com.lightningpom.asset.core.usecase.PullFileUseCase;
import com.lightningpom.asset.core.usecase.ReadAssetFileUseCase;
import com.lightningpom.asset.core.usecase.WriteAssetFileUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.FilePullGateway.FilePull;
import com.lightningpom.core.port.FilePullGateway.Pulled;
import com.lightningpom.core.port.FilePushGateway.FilePush;
import com.lightningpom.core.port.FilePushGateway.Pushed;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.PushFileUseCase;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The application boundary for the four routes that move a whole file across it: the agent's two directions and
 * the SSH asset's two.
 *
 * <p>The controllers used to hold {@link TransferSpool} themselves, which made an adapter the web layer's
 * collaborator: the spool is the control plane's own ground for bytes in motion, and the ordering it enforces
 * (land before a push is declared, publish and verify before the first response byte, hold while a response is
 * written, take the file back afterwards) is a rule about transfers rather than about HTTP. Keeping that rule in
 * one object is what lets the two faces - the agent and the asset - share the lifecycle instead of each spelling
 * it out beside its own endpoint, and it is why a controller here names an operation rather than a temporary
 * file.
 *
 * <p>The use cases still own authorization, the audit pair and the bounds; this class only sequences them with
 * the spool. A refusal therefore travels out of here unchanged - the HTTP advice keeps deciding every status.
 *
 * <p>Registered by component scan beside the controllers it serves: the hand-wired configuration package names
 * the domain's adapters, and this layer names no adapter at all beyond the spool it exists to hold.
 */
@Component
public final class FileStreamService {

    private final TransferSpool spool;
    private final PushFileUseCase pushFile;
    private final PullFileUseCase pullFile;
    private final WriteAssetFileUseCase writeAssetFile;
    private final ReadAssetFileUseCase readAssetFile;

    public FileStreamService(
            TransferSpool spool,
            PushFileUseCase pushFile,
            PullFileUseCase pullFile,
            WriteAssetFileUseCase writeAssetFile,
            ReadAssetFileUseCase readAssetFile) {
        this.spool = spool;
        this.pushFile = pushFile;
        this.pullFile = pullFile;
        this.writeAssetFile = writeAssetFile;
        this.readAssetFile = readAssetFile;
    }

    /**
     * Lands one upload on the control plane's spool, declares it, and takes the temporary file back.
     *
     * <p>A client-supplied {@code transferId} is a resume and the use case decides whether this tenant may carry
     * on under it; without one the id is minted here, which keeps the controller from owning an identifier the
     * ledger and the audit chain both name.
     *
     * <p>The spool file is removed in every outcome - delivered, refused, or the use case throwing - because it
     * is the control plane's ground and not a second copy of the customer's file that outlives the request.
     */
    public Pushed push(
            Principal caller,
            TenantId tenant,
            AgentId agentId,
            String transferId,
            String rootId,
            String path,
            boolean replace,
            InputStream content,
            Instant now) {
        boolean resuming = transferId != null && !transferId.isBlank();
        String id = resuming ? transferId : UUID.randomUUID().toString();
        try (Upload landed = receive(content)) {
            FilePush request = new FilePush(id, landed.file, rootId, path, landed.sizeBytes, landed.sha256, replace);
            return resuming
                    ? pushFile.resume(caller, tenant, agentId, request, now)
                    : pushFile.push(caller, tenant, agentId, request, now);
        }
    }

    /**
     * The asset half of the same upload: the spool measures the part, the use case copies it onto the host under
     * {@code MANAGE_FILES}, and the temporary file is taken back in every outcome.
     */
    public AssetFileGateway.Written upload(
            Principal caller, UUID assetId, String path, boolean replace, InputStream content, Instant now) {
        try (Upload landed = receive(content)) {
            return writeAssetFile.upload(caller, assetId, path, landed.file, replace, now);
        }
    }

    /**
     * Receives one agent pull into the spool and answers the published file, already verified by the gateway.
     *
     * <p>A transferred file is not delivered by this method: the caller writes the headers it decided before the
     * first byte, then hands the stream to {@link #deliver}. That split is what keeps a refusal a status code
     * instead of a truncated body wearing a 200.
     */
    public Download pullFromAgent(
            Principal caller, TenantId tenant, AgentId agentId, String rootId, String path, Instant now) {
        String transferId = UUID.randomUUID().toString();
        Path destination = spool.allocateDownload(transferId);
        Pulled pulled =
                pullFile.pull(caller, tenant, agentId, new FilePull(transferId, rootId, path, destination), now);
        return new Download(pulled.destination(), pulled.sizeBytes(), pulled.sha256());
    }

    /**
     * Receives one SSH asset's file into the same spool. The destination is taken back on refusal as well as
     * after delivery: the asset read has already written whatever it managed to copy before it failed, and a
     * failed download is not a reason to keep it.
     */
    public Download pullFromAsset(Principal caller, UUID assetId, String path, Instant now) {
        String transferId = UUID.randomUUID().toString();
        Path destination = spool.allocateDownload(transferId);
        try {
            AssetFileGateway.Downloaded downloaded = readAssetFile.download(caller, assetId, path, destination, now);
            return new Download(destination, downloaded.size(), OpaqueBytes.fromHex(downloaded.sha256()));
        } catch (RuntimeException refused) {
            spool.discard(destination);
            return Failures.rethrow(refused);
        }
    }

    /**
     * Writes a published download out and takes its spool file back.
     *
     * <p>The hold and the delete are one operation here for the reason they always were: the spool is also the
     * thing whose sweep reads an age, so a file being written into a response has to be marked by the same
     * object that would collect it, or a slow download is a truncated body. The {@code finally} covers the
     * client hanging up as well as success - an abandoned response must not pin a customer's file on this disk.
     */
    public void deliver(Download download, OutputStream out) throws IOException {
        try {
            spool.deliverTo(download.destination, out);
        } finally {
            spool.discard(download.destination);
        }
    }

    /** Land an upload and report what landed; the file is held until the returned object is closed. */
    private Upload receive(InputStream content) {
        TransferSpool.Spooled landed = spool.receive(content);
        return new Upload(spool, landed.file(), landed.sizeBytes(), landed.sha256());
    }

    /** One upload as it sits on the spool, with the two numbers that were measured while it was copied. */
    private record Upload(TransferSpool spool, Path file, long sizeBytes, OpaqueBytes sha256) implements AutoCloseable {
        @Override
        public void close() {
            spool.discard(file);
        }
    }

    /**
     * A published download the caller may serve: the size and digest it must state, and the spool path only
     * {@link #deliver} touches. The path stays private so no controller can read around the hold.
     */
    public static final class Download {

        private final Path destination;
        private final long sizeBytes;
        private final OpaqueBytes sha256;

        private Download(Path destination, long sizeBytes, OpaqueBytes sha256) {
            this.destination = destination;
            this.sizeBytes = sizeBytes;
            this.sha256 = sha256;
        }

        public long sizeBytes() {
            return sizeBytes;
        }

        public OpaqueBytes sha256() {
            return sha256;
        }
    }
}
