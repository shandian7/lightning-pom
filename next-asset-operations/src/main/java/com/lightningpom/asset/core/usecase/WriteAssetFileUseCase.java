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
import com.lightningpom.asset.core.asset.AssetFileConflictException;
import com.lightningpom.asset.core.asset.AssetFileGateway;
import com.lightningpom.asset.core.asset.AssetFileGateway.ExtractReport;
import com.lightningpom.asset.core.asset.AssetFileGateway.Written;
import com.lightningpom.asset.core.asset.AssetFileNotFoundException;
import com.lightningpom.asset.core.asset.AssetFilePartialOperationException;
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
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The write half of file management on an SSH asset: replace a text body, upload a file, create a directory,
 * rename an entry, delete an entry. One class because they are one permission and one audit family, and because
 * a second class writing the same verbs would make the chain unable to answer "who did this" from the action.
 *
 * <p>Every attempt is one event, refusal included. A refusal is the more valuable half here: "somebody tried to
 * delete {@code /etc}" and "somebody deleted it" are different facts, and the first one has no other record.
 * The detail names the path and the numbers, never the content and never a credential.
 *
 * <p>Authorization happens before the asset is looked up, and the path is normalised before a connection opens,
 * so a caller who may not write and a request that names nowhere both stop without touching the host. Neither
 * writes a chain row: a malformed request or a missing grant is not an operation on a customer machine.
 *
 * <p><b>When the audit write rolls back, the change on the host stands.</b> The SFTP side effect happens
 * outside the unit of work by design - holding a connection while a slow host answers is the shape this
 * project refuses - so a bookkeeping failure cannot un-write a file that was already written. What remains
 * is the same evidence a dispatch keeps: a structured WARN without the path's content and one tick of
 * {@link AuditGapCounter}, which the operations page exposes. The attempt's own result still returns or the
 * failure still throws - hiding neither behind the rollback.
 */
public final class WriteAssetFileUseCase {

    public static final String WRITE_ACTION = "file.write";
    public static final String UPLOAD_ACTION = "file.upload";
    public static final String MKDIR_ACTION = "file.mkdir";
    public static final String RENAME_ACTION = "file.rename";
    public static final String DELETE_ACTION = "file.delete";
    public static final String CHMOD_ACTION = "file.chmod";
    public static final String EXTRACT_ACTION = "file.extract";
    public static final String COMPRESS_ACTION = "file.compress";

    /** The request carries the mode as four octal digits with a leading zero, e.g. {@code 0644}. */
    private static final Pattern MODE_SHAPE = Pattern.compile("0[0-7]{3}");

    private static final System.Logger LOG = System.getLogger(WriteAssetFileUseCase.class.getName());

    private final AssetStore assets;
    private final AssetSecretCipher cipher;
    private final AssetFileGateway files;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public WriteAssetFileUseCase(
            AssetStore assets,
            AssetSecretCipher cipher,
            AssetFileGateway files,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this(assets, cipher, files, audit, unitOfWork, new AuditGapCounter());
    }

    public WriteAssetFileUseCase(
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

    public Written writeText(
            Principal caller, UUID assetId, String path, String content, String expectedSha256, Instant now) {
        Asset asset = authorizeAndFind(caller, assetId);
        String normalized = AssetPath.normalize(path);
        return attempt(
                caller,
                assetId,
                normalized,
                WRITE_ACTION,
                now,
                () -> files.writeText(asset, cipher.open(asset.secret()), normalized, content, expectedSha256),
                written -> "bytes=" + written.size() + " sha256=" + written.sha256());
    }

    public Written upload(Principal caller, UUID assetId, String path, Path source, boolean replace, Instant now) {
        Asset asset = authorizeAndFind(caller, assetId);
        String normalized = AssetPath.normalize(path);
        return attempt(
                caller,
                assetId,
                normalized,
                UPLOAD_ACTION,
                now,
                () -> files.upload(asset, cipher.open(asset.secret()), normalized, source, replace),
                written -> "bytes=" + written.size() + " sha256=" + written.sha256() + " replace=" + replace);
    }

    public void mkdir(Principal caller, UUID assetId, String path, Instant now) {
        Asset asset = authorizeAndFind(caller, assetId);
        String normalized = AssetPath.normalize(path);
        attemptVoid(
                caller,
                assetId,
                normalized,
                MKDIR_ACTION,
                now,
                () -> files.mkdir(asset, cipher.open(asset.secret()), normalized));
    }

    public void rename(Principal caller, UUID assetId, String path, String newName, Instant now) {
        Asset asset = authorizeAndFind(caller, assetId);
        String normalized = AssetPath.normalize(path);
        attemptVoid(
                caller,
                assetId,
                normalized,
                RENAME_ACTION,
                now,
                () -> files.rename(asset, cipher.open(asset.secret()), normalized, newName));
    }

    public void delete(Principal caller, UUID assetId, String path, boolean recursive, Instant now) {
        Asset asset = authorizeAndFind(caller, assetId);
        String normalized = AssetPath.normalize(path);
        attemptVoid(
                caller,
                assetId,
                normalized,
                DELETE_ACTION,
                now,
                () -> files.delete(asset, cipher.open(asset.secret()), normalized, recursive));
    }

    /**
     * Changes one entry's mode. The mode is parsed before the attempt so a malformed request is refused like a
     * malformed path: it never reaches the host, and it writes no chain row, because "somebody typed 8777" is
     * not an operation on a customer machine.
     */
    public void chmod(Principal caller, UUID assetId, String path, String mode, Instant now) {
        Asset asset = authorizeAndFind(caller, assetId);
        String normalized = AssetPath.normalize(path);
        int bits = parseMode(mode);
        attemptVoid(
                caller,
                assetId,
                normalized,
                CHMOD_ACTION,
                now,
                "mode=" + mode,
                () -> files.chmod(asset, cipher.open(asset.secret()), normalized, bits));
    }

    private static int parseMode(String mode) {
        if (mode == null || !MODE_SHAPE.matcher(mode).matches()) {
            throw new IllegalArgumentException("mode must be four octal digits from 0000 to 0777 (setuid, setgid"
                    + " and sticky are outside this route, so a mode the listing shows as 4xxx/2xxx/1xxx cannot be"
                    + " written back unchanged); got: " + mode);
        }
        return Integer.parseInt(mode, 8);
    }

    /**
     * Extracts an archive into a remote directory. A partial upload cannot be rolled back, so that failure gets
     * its own detail: the chain says how many files had already landed instead of calling the attempt atomic.
     */
    public ExtractReport extract(
            Principal caller, UUID assetId, String path, String targetPath, boolean replace, Instant now) {
        Asset asset = authorizeAndFind(caller, assetId);
        String archive = AssetPath.normalize(path);
        String target = AssetPath.normalize(targetPath);
        try {
            ExtractReport report = files.extract(asset, cipher.open(asset.secret()), archive, target, replace);
            record(
                    caller,
                    assetId,
                    EXTRACT_ACTION,
                    archive,
                    "to=" + target + " outcome=ok files=" + report.files() + " bytes=" + report.bytes() + " replace="
                            + replace,
                    now);
            return report;
        } catch (AssetFilePartialOperationException partial) {
            record(
                    caller,
                    assetId,
                    EXTRACT_ACTION,
                    archive,
                    "to=" + target + " outcome=failed reason=partial files=" + partial.completed(),
                    now);
            throw partial;
        } catch (RuntimeException failure) {
            record(
                    caller,
                    assetId,
                    EXTRACT_ACTION,
                    archive,
                    "to=" + target + " outcome=failed reason=" + reasonOf(failure),
                    now);
            return Failures.rethrow(failure);
        }
    }

    /** Builds one zip from selected entries; the archive path is the target the operator named. */
    public Written compress(
            Principal caller, UUID assetId, List<String> paths, String targetPath, boolean replace, Instant now) {
        Asset asset = authorizeAndFind(caller, assetId);
        String target = AssetPath.normalize(targetPath);
        if (!target.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            throw new IllegalArgumentException(target + " must end in .zip");
        }
        if (paths == null || paths.isEmpty()) {
            throw new IllegalArgumentException("select at least one file or directory to compress");
        }
        List<String> selected = paths.stream().map(AssetPath::normalize).toList();
        return attempt(
                caller,
                assetId,
                target,
                COMPRESS_ACTION,
                now,
                () -> files.compress(asset, cipher.open(asset.secret()), selected, target, replace),
                written -> "to=" + target + " count=" + selected.size() + " bytes=" + written.size() + " sha256="
                        + written.sha256() + " replace=" + replace + " format=zip");
    }

    private Asset authorizeAndFind(Principal caller, UUID assetId) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_FILES, caller.tenant());
        Asset asset = assets.find(caller.tenant(), assetId).orElseThrow(AssetNotFoundException::new);
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_FILES, ResourceType.ASSET, caller.tenant(), asset.id(), asset.createdBy());
        // The same rule the terminal and the read side enforce: without a pin the gateway's verifier would
        // accept whoever answers at that address and hand them the stored credential inside the same call.
        // A write can never be the first contact either, because a first contact is exactly the moment an
        // impostor would otherwise receive both the credential and the power to change the machine.
        if (asset.hostKeyFingerprint() == null) {
            throw new HostKeyUnpinnedException(
                    "this asset has no pinned host key yet; probe it once before changing files");
        }
        return asset;
    }

    private <T> T attempt(
            Principal caller,
            UUID assetId,
            String path,
            String action,
            Instant now,
            Supplier<T> operation,
            Function<T, String> success) {
        try {
            T result = operation.get();
            record(caller, assetId, action, path, "outcome=ok " + success.apply(result), now);
            return result;
        } catch (RuntimeException failure) {
            record(caller, assetId, action, path, "outcome=failed reason=" + reasonOf(failure), now);
            return Failures.rethrow(failure);
        }
    }

    private void attemptVoid(
            Principal caller, UUID assetId, String path, String action, Instant now, Runnable operation) {
        attemptVoid(caller, assetId, path, action, now, "", operation);
    }

    private void attemptVoid(
            Principal caller,
            UUID assetId,
            String path,
            String action,
            Instant now,
            String successDetail,
            Runnable operation) {
        try {
            operation.run();
            record(
                    caller,
                    assetId,
                    action,
                    path,
                    "outcome=ok" + (successDetail.isEmpty() ? "" : " " + successDetail),
                    now);
        } catch (RuntimeException failure) {
            record(caller, assetId, action, path, "outcome=failed reason=" + reasonOf(failure), now);
            Failures.rethrow(failure);
        }
    }

    private static String reasonOf(RuntimeException failure) {
        return switch (failure) {
            case AssetFileConflictException _ -> "conflict";
            case AssetFileNotFoundException _ -> "not_found";
            case AssetFileAccessDeniedException _ -> "denied";
            case IllegalArgumentException _ -> "invalid";
            default -> "unreachable";
        };
    }

    private void record(Principal caller, UUID assetId, String action, String path, String outcome, Instant now) {
        String bounded = AuditDetails.checked("path=" + path + " " + outcome);
        try {
            unitOfWork.run(() -> audit.append(
                    AuditEvent.of(caller.tenant(), caller.id(), action, AuditTargets.ASSET + assetId, bounded, now)));
        } catch (RuntimeException rolledBack) {
            // The SFTP side effect stands either way; this line is the only evidence the chain lost the row.
            AuditGapSupport.record(
                    auditGaps,
                    LOG,
                    "action=" + action + " assetId=" + assetId + " tenant=" + caller.tenant(),
                    rolledBack);
        }
    }
}
