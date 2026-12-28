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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.asset.core.asset.AssetFileAccessDeniedException;
import com.lightningpom.asset.core.asset.AssetFileGateway;
import com.lightningpom.asset.core.asset.AssetFileGateway.Downloaded;
import com.lightningpom.asset.core.asset.AssetFileGateway.TextFile;
import com.lightningpom.asset.core.asset.AssetFileNotFoundException;
import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.asset.core.asset.AssetPath;
import com.lightningpom.asset.core.terminal.HostKeyUnpinnedException;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

/**
 * The two ways bytes leave an SSH asset: a text body the editor may show, and the whole file as a download.
 * Both are one audited operation, because both hand a customer's file to a person.
 *
 * <p>One event per attempt, success or failure. A failed read is not noise here: "somebody tried to open
 * {@code /etc/shadow}" and "somebody read it" are different facts, and only the second one needs the server's
 * permission bits to have agreed. The detail carries the path and the numbers, never the content.
 *
 * <p>The connection is opened and closed inside one gateway call, outside any database transaction except the
 * one that records the outcome. Holding a connection while a transaction waits, or a transaction while a slow
 * host answers, is the shape this project refuses elsewhere.
 *
 * <p>That split has the dispatch consequence too: when the recording transaction rolls back, the bytes have
 * already left the asset. The read's result still returns or its failure still throws, and the loss keeps the
 * same evidence every other gateway-backed use case writes - a structured WARN and one tick of
 * {@link AuditGapCounter}, which the operations page exposes.
 */
public final class ReadAssetFileUseCase {

    public static final String DOWNLOAD_ACTION = "file.download";

    private static final System.Logger LOG = System.getLogger(ReadAssetFileUseCase.class.getName());

    private final AssetStore assets;
    private final AssetSecretCipher cipher;
    private final AssetFileGateway files;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public ReadAssetFileUseCase(
            AssetStore assets,
            AssetSecretCipher cipher,
            AssetFileGateway files,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this(assets, cipher, files, audit, unitOfWork, new AuditGapCounter());
    }

    public ReadAssetFileUseCase(
            AssetStore assets,
            AssetSecretCipher cipher,
            AssetFileGateway files,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this.assets = assets;
        this.cipher = cipher;
        this.files = files;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
    }

    public TextFile text(Principal caller, UUID assetId, String path, Instant now) {
        Asset asset = authorizeAndFind(caller, assetId);
        String normalized = AssetPath.normalize(path);
        try {
            TextFile file = files.readText(asset, cipher.open(asset.secret()), normalized);
            record(caller, assetId, normalized, "outcome=ok bytes=" + file.size() + " sha256=" + file.sha256(), now);
            return file;
        } catch (RuntimeException failure) {
            record(caller, assetId, normalized, "outcome=failed reason=" + reasonOf(failure), now);
            return Failures.rethrow(failure);
        }
    }

    public Downloaded download(Principal caller, UUID assetId, String path, Path destination, Instant now) {
        Asset asset = authorizeAndFind(caller, assetId);
        String normalized = AssetPath.normalize(path);
        try {
            Downloaded downloaded = files.download(asset, cipher.open(asset.secret()), normalized, destination);
            record(
                    caller,
                    assetId,
                    normalized,
                    "outcome=ok bytes=" + downloaded.size() + " sha256=" + downloaded.sha256(),
                    now);
            return downloaded;
        } catch (RuntimeException failure) {
            record(caller, assetId, normalized, "outcome=failed reason=" + reasonOf(failure), now);
            return Failures.rethrow(failure);
        }
    }

    private Asset authorizeAndFind(Principal caller, UUID assetId) {
        RoleBasedAuthorizer.require(caller, Action.READ_FILES, caller.tenant());
        Asset asset = assets.find(caller.tenant(), assetId).orElseThrow(AssetNotFoundException::new);
        RoleBasedAuthorizer.requireRow(
                caller, Action.READ_FILES, ResourceType.ASSET, caller.tenant(), asset.id(), asset.createdBy());
        // The same rule the terminal enforces: without a pin the gateway's verifier would accept whoever
        // answers at that address and hand them the stored credential inside the same call. Probing once is
        // the only path that turns a first contact into a pin, so a read can never be the first contact.
        if (asset.hostKeyFingerprint() == null) {
            throw new HostKeyUnpinnedException(
                    "this asset has no pinned host key yet; probe it once before reading files");
        }
        return asset;
    }

    /**
     * A coarse word, not the exception's message: the message is for the caller and is bounded by the HTTP
     * advice, while the chain is read months later and needs a value a filter can use.
     */
    private static String reasonOf(RuntimeException failure) {
        return switch (failure) {
            case AssetFileNotFoundException _ -> "not_found";
            case AssetFileAccessDeniedException _ -> "denied";
            case IllegalArgumentException _ -> "invalid";
            default -> "unreachable";
        };
    }

    private void record(Principal caller, UUID assetId, String path, String outcome, Instant now) {
        String bounded = AuditDetails.checked("path=" + path + " " + outcome);
        try {
            unitOfWork.run(() -> audit.append(AuditEvent.of(
                    caller.tenant(), caller.id(), DOWNLOAD_ACTION, AuditTargets.ASSET + assetId, bounded, now)));
        } catch (RuntimeException rolledBack) {
            // The bytes already left the asset; this line is the only evidence the chain lost the row.
            AuditGapSupport.record(
                    auditGaps,
                    LOG,
                    "action=" + DOWNLOAD_ACTION + " assetId=" + assetId + " tenant=" + caller.tenant(),
                    rolledBack);
        }
    }
}
