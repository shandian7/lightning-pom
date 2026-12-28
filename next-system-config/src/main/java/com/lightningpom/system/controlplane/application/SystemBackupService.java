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
package com.lightningpom.system.controlplane.application;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.system.SystemBackup;
import com.lightningpom.core.system.SystemBackupStore;
import com.lightningpom.system.core.system.PlatformDatabase;
import com.lightningpom.system.core.system.SystemBackupKey;
import com.lightningpom.system.core.system.SystemBackupObjectStore;
import com.lightningpom.system.core.system.SystemBackupUnavailableException;
import com.lightningpom.system.core.system.SystemBackupUnsupportedException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Platform backups: a consistent database dump, a manifest, AES-256-GCM under a key that is not the asset
 * keyring, and a restore that stages rather than hot-swaps the live database.
 *
 * <p>The platform never replaces its own database file while it is running. Restore decrypts and verifies into
 * a staging directory and writes a marker; applying it is an operator step with the process stopped, which is
 * the only version of "restore" that cannot corrupt a running database.
 */
public final class SystemBackupService {

    public static final String CREATE_ACTION = "system.backup.create";
    public static final String DELETE_ACTION = "system.backup.delete";
    public static final String RESTORE_ACTION = "system.backup.restore";

    private static final int FORMAT = 1;
    private static final byte[] MAGIC = "LIGHTNINGPOMBAK1".getBytes(StandardCharsets.US_ASCII);
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final PlatformDatabase database;
    private final SystemBackupStore store;
    private final SystemBackupKey key;
    private final Path directory;
    private final SystemBackupObjectStore objects;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public SystemBackupService(
            PlatformDatabase database,
            SystemBackupStore store,
            SystemBackupKey key,
            Path directory,
            SystemBackupObjectStore objects,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.database = database;
        this.store = store;
        this.key = key;
        this.directory = directory;
        this.objects = objects;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public List<SystemBackup> list() {
        requirePlatformAdmin();
        return store.list();
    }

    public SystemBackup create(String actor, String note, Instant now) {
        requirePlatformAdmin();
        requireKey();
        try {
            Files.createDirectories(directory);
            UUID id = UUID.randomUUID();
            Path temp = Files.createTempDirectory(directory, "tmp-");
            try {
                Path dump = databaseDump(temp);
                Path manifest = temp.resolve("manifest.txt");
                String manifestText = String.join(
                        "\n",
                        "format=" + FORMAT,
                        "createdAt=" + now,
                        "database=" + databaseName(),
                        "file=" + dump.getFileName(),
                        "sha256=" + sha256(dump),
                        "");
                Files.writeString(manifest, manifestText, StandardCharsets.UTF_8);
                byte[] archive = zip(List.of(dump, manifest));
                byte[] sealed = encrypt(archive, key);
                Path target = directory.resolve(id + ".lightningpombak");
                Files.write(target, sealed);
                String remoteKey = objects == null ? null : id + ".lightningpombak";
                if (remoteKey != null) {
                    try {
                        objects.put(remoteKey, sealed);
                    } catch (RuntimeException e) {
                        Files.deleteIfExists(target);
                        return Failures.rethrow(e);
                    }
                }
                SystemBackup backup = new SystemBackup(
                        id,
                        FORMAT,
                        now,
                        sealed.length,
                        sha256(sealed),
                        target.toString(),
                        remoteKey,
                        SystemBackup.Status.READY,
                        actor,
                        bounded(note));
                unitOfWork.run(() -> {
                    store.create(backup);
                    audit.append(AuditEvent.of(
                            TenantId.STANDALONE,
                            actor,
                            CREATE_ACTION,
                            AuditTargets.SYSTEM_BACKUP + id,
                            AuditDetails.of(
                                    "bytes",
                                    Long.toString(sealed.length),
                                    "digest",
                                    backup.sha256().substring(0, 12)),
                            now));
                });
                return backup;
            } finally {
                deleteRecursively(temp);
            }
        } catch (IOException e) {
            throw new IllegalStateException("the backup could not be written: " + e.getMessage(), e);
        }
    }

    public void delete(String actor, UUID id, Instant now) {
        requirePlatformAdmin();
        SystemBackup backup = store.find(id).orElseThrow(() -> new IllegalArgumentException("no backup " + id));
        try {
            Files.deleteIfExists(Path.of(backup.storagePath()));
        } catch (IOException e) {
            throw new IllegalStateException("the backup file could not be removed: " + e.getMessage(), e);
        }
        if (objects != null && backup.remoteKey() != null) {
            objects.delete(backup.remoteKey());
        }
        unitOfWork.run(() -> {
            store.delete(id);
            audit.append(AuditEvent.of(
                    TenantId.STANDALONE,
                    actor,
                    DELETE_ACTION,
                    AuditTargets.SYSTEM_BACKUP + id,
                    AuditDetails.of("bytes", Long.toString(backup.sizeBytes())),
                    now));
        });
    }

    /** Decrypts and verifies into a staging directory; the caller must stop the process before applying it. */
    public RestoreResult restore(String actor, UUID id, Instant now) {
        requirePlatformAdmin();
        requireKey();
        SystemBackup backup = store.find(id).orElseThrow(() -> new IllegalArgumentException("no backup " + id));
        byte[] sealed;
        try {
            sealed = Files.readAllBytes(Path.of(backup.storagePath()));
        } catch (IOException localMissing) {
            if (objects == null || backup.remoteKey() == null) {
                throw new IllegalStateException(
                        "the backup file cannot be read: " + localMissing.getMessage(), localMissing);
            }
            sealed = objects.get(backup.remoteKey());
        }
        if (!sha256(sealed).equals(backup.sha256())) {
            throw new IllegalStateException("the backup file no longer matches its recorded SHA-256");
        }
        try {
            Path staging = directory.resolve("restore").resolve(id.toString());
            Files.createDirectories(staging);
            unzip(decrypt(sealed, key), staging);
            Files.writeString(
                    staging.resolve("RESTORE-REQUIRED.txt"),
                    "Stop the platform, replace the database with the staged dump, then start it again.\n",
                    StandardCharsets.UTF_8);
            unitOfWork.run(() -> {
                store.updateStatus(id, SystemBackup.Status.RESTORE_STAGED);
                audit.append(AuditEvent.of(
                        TenantId.STANDALONE,
                        actor,
                        RESTORE_ACTION,
                        AuditTargets.SYSTEM_BACKUP + id,
                        AuditDetails.of("path", staging.toString(), "result", "staged"),
                        now));
            });
            return new RestoreResult(id, staging.toString(), true);
        } catch (IOException e) {
            throw new IllegalStateException("the backup could not be staged: " + e.getMessage(), e);
        }
    }

    private Path databaseDump(Path temp) throws IOException {
        String product = database.vendorName();
        if (product != null && product.toLowerCase(Locale.ROOT).contains("sqlite")) {
            Path dump = temp.resolve("database.db");
            database.snapshotTo(dump);
            return dump;
        }
        throw new SystemBackupUnsupportedException(
                "this build can snapshot SQLite; MySQL backups are an operator-run dump documented in the"
                        + " backup/restore runbook");
    }

    private String databaseName() {
        String product = database.vendorName();
        return product == null ? "unknown" : product;
    }

    private void requirePlatformAdmin() {
        var snapshot = PermissionContext.current();
        if (snapshot == null || !snapshot.platformAdmin()) {
            throw new AuthorizationException("only a platform administrator may read or write platform backups");
        }
    }

    private void requireKey() {
        if (key == null) {
            throw new SystemBackupUnavailableException("lightningpom.system.backup-key is not configured");
        }
    }

    private static String bounded(String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        return note.length() <= 256 ? note : note.substring(0, 256);
    }

    static byte[] encrypt(byte[] plain, SystemBackupKey key) {
        try {
            byte[] iv = new byte[IV_BYTES];
            SecureRandom.getInstanceStrong().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key.bytes(), "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plain);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.writeBytes(MAGIC);
            out.writeBytes(iv);
            out.writeBytes(ciphertext);
            return out.toByteArray();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the backup could not be encrypted", e);
        }
    }

    static byte[] decrypt(byte[] sealed, SystemBackupKey key) {
        try {
            if (sealed.length < MAGIC.length + IV_BYTES + TAG_BITS / 8) {
                throw new IllegalStateException("the backup file is truncated");
            }
            for (int i = 0; i < MAGIC.length; i++) {
                if (sealed[i] != MAGIC[i]) {
                    throw new IllegalStateException("the backup file has no known header");
                }
            }
            byte[] iv = Arrays.copyOfRange(sealed, MAGIC.length, MAGIC.length + IV_BYTES);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key.bytes(), "AES"), new GCMParameterSpec(TAG_BITS, iv));
            return cipher.doFinal(Arrays.copyOfRange(sealed, MAGIC.length + IV_BYTES, sealed.length));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("the backup cannot be opened with this key", e);
        }
    }

    private static byte[] zip(List<Path> files) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Path file : files) {
                Path fileName = file.getFileName();
                zip.putNextEntry(new ZipEntry(fileName == null ? "" : fileName.toString()));
                try (InputStream in = Files.newInputStream(file)) {
                    in.transferTo(zip);
                }
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static void unzip(byte[] archive, Path target) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                Path file = target.resolve(entry.getName()).normalize();
                if (!file.startsWith(target)) {
                    throw new IllegalStateException("the backup archive escapes its staging directory");
                }
                Path parent = file.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                try (var out = Files.newOutputStream(file)) {
                    zip.transferTo(out);
                }
            }
        }
    }

    private static String sha256(Path file) throws IOException {
        // Streamed, not readAllBytes: a backup is the whole database, and buffering it to hash it would put a
        // copy the size of the estate on the heap of a standalone process that may be small.
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file);
                    DigestInputStream din = new DigestInputStream(in, digest)) {
                // transferTo drains the whole file while the digest stream updates the hash on every read.
                din.transferTo(OutputStream.nullOutputStream());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static void deleteRecursively(Path root) {
        try (var stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException bestEffortFailure) {
                    // best effort on the temporary tree

                    System.getLogger(SystemBackupService.class.getName())
                            .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
                }
            });
        } catch (IOException bestEffortFailure) {
            // same

            System.getLogger(SystemBackupService.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    public record RestoreResult(UUID id, String stagingPath, boolean restartRequired) {}
}
