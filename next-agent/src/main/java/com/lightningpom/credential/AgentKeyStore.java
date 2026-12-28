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
package com.lightningpom.credential;

import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * Holds the agent's long-lived identity: an Ed25519 key pair generated once and reused for every
 * session. The control plane stores only the public half, so these files are the whole credential
 * and must stay unreadable to anyone else on the machine.
 *
 * <p>The private file is staged with owner-only POSIX permissions and moved atomically into place. Filesystems
 * that cannot enforce owner-only access are refused rather than silently storing the credential with broader
 * permissions.
 */
public final class AgentKeyStore {

    private static final String ALGORITHM = "Ed25519";
    private static final String PRIVATE_FILE = "agent-identity.pkcs8";
    private static final String PUBLIC_FILE = "agent-identity.pub";
    private static final byte[] INTEGRATION_PROBE = "lightningpom-key-check".getBytes(StandardCharsets.UTF_8);
    private static final String ENROLLED_FILE = "agent-enrolled";

    private final Path directory;

    public AgentKeyStore(Path directory) {
        this.directory = directory;
    }

    /**
     * True when this machine has already spent an enrollment code <em>for the key it is holding now</em>.
     *
     * <p>Bound to the key rather than a bare flag on purpose: a code can be spent once, so a machine that was
     * given a new key pair must be allowed to enroll again, while one that lost its marker file cannot sneak a
     * second agent row for a key the control plane already knows.
     */
    public boolean isEnrolled(AgentIdentity identity) {
        try {
            return Files.readString(directory.resolve(ENROLLED_FILE))
                    .trim()
                    .equals(identity.publicKey().toHex());
        } catch (IOException _) {
            return false;
        }
    }

    /**
     * Record that the code was spent, so the next restart of this same identity does not present a used-up
     * credential and get refused for what looks like an attack on itself.
     */
    /**
     * Record that the code was spent, so the next restart of this same identity does not present a used-up
     * credential and get refused for what looks like an attack on itself.
     *
     * <p>The marker replaces the old one atomically. A plain {@code writeString} truncated the file first,
     * so a crash between truncate and write left a marker that named no key: the machine would present a
     * spent code again on the next boot and be refused for a reason that looks like an attack.
     */
    public synchronized void markEnrolled(AgentIdentity identity) throws IOException {
        Files.createDirectories(directory);
        Path marker = directory.resolve(ENROLLED_FILE);
        Path staging = Files.createTempFile(directory, ENROLLED_FILE, ".tmp");
        try {
            Files.writeString(staging, identity.publicKey().toHex());
            try {
                Files.move(staging, marker, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException _) {
                // Some filesystems cannot promise the rename is atomic; the move is still all-or-nothing
                // from a reader's point of view, unlike truncating the marker in place.
                Files.move(staging, marker, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    /**
     * Loads the stored identity, generating and persisting one on first run.
     */
    public synchronized AgentIdentity loadOrGenerate() throws IOException {
        Path privateFile = directory.resolve(PRIVATE_FILE);
        Path publicFile = directory.resolve(PUBLIC_FILE);

        if (Files.exists(privateFile)) {
            return read(privateFile, publicFile);
        }
        if (Files.exists(publicFile)) {
            throw new IOException(PRIVATE_FILE + " is missing while " + publicFile.getFileName()
                    + " exists; refusing to replace a half-present identity");
        }

        Files.createDirectories(directory);
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());

        if (!writePrivate(privateFile, pair.getPrivate().getEncoded())) {
            return read(privateFile, publicFile);
        }
        Files.writeString(publicFile, publicKey.toHex());
        return new AgentIdentity(pair.getPrivate(), publicKey);
    }

    private AgentIdentity read(Path privateFile, Path publicFile) throws IOException {
        ensureOwnerOnly(privateFile);
        if (!Files.exists(publicFile)) {
            throw new IOException("missing " + publicFile.getFileName() + " next to a stored private key");
        }

        PrivateKey privateKey = restorePrivate(Base64.getMimeDecoder().decode(unwrap(Files.readString(privateFile))));
        OpaqueBytes publicKey = OpaqueBytes.fromHex(Files.readString(publicFile).trim());

        if (!keyPairMatches(privateKey, publicKey)) {
            throw new IOException("stored key pair is inconsistent: " + privateFile.getFileName()
                    + " does not sign what " + publicFile.getFileName() + " verifies");
        }
        return new AgentIdentity(privateKey, publicKey);
    }

    /**
     * PEM-style armoring, so the file is a text artifact that survives copy/paste and diffs.
     */
    private static boolean writePrivate(Path file, byte[] encoded) throws IOException {
        String body = Base64.getMimeEncoder(64, System.lineSeparator().getBytes(StandardCharsets.UTF_8))
                .encodeToString(encoded);
        byte[] armored = ("-----BEGIN ED25519 PRIVATE KEY-----" + System.lineSeparator() + body + System.lineSeparator()
                        + "-----END ED25519 PRIVATE KEY-----" + System.lineSeparator())
                .getBytes(StandardCharsets.UTF_8);
        Path staging;
        try {
            Path parent = Objects.requireNonNull(file.toAbsolutePath().getParent(), "key file has no parent");
            staging = Files.createTempFile(
                    parent,
                    PRIVATE_FILE,
                    ".tmp",
                    PosixFilePermissions.asFileAttribute(
                            EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)));
        } catch (UnsupportedOperationException unsupported) {
            throw new IOException("private key storage requires a POSIX filesystem", unsupported);
        }
        try {
            try (FileChannel channel = FileChannel.open(staging, StandardOpenOption.WRITE)) {
                channel.write(ByteBuffer.wrap(armored));
                channel.force(true);
            }
            ensureOwnerOnly(staging);
            try {
                Files.move(staging, file, StandardCopyOption.ATOMIC_MOVE);
            } catch (FileAlreadyExistsException _) {
                return false;
            } catch (AtomicMoveNotSupportedException unsupported) {
                throw new IOException("the private key directory does not support atomic moves", unsupported);
            }
            ensureOwnerOnly(file);
            return true;
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private static String unwrap(String armored) throws IOException {
        String body = armored.replaceAll("-----BEGIN [^-]+-----", "")
                .replaceAll("-----END [^-]+-----", "")
                .trim();
        if (body.isEmpty()) {
            throw new IOException("private key file holds no material");
        }
        return body;
    }

    private static void ensureOwnerOnly(Path file) throws IOException {
        if (Files.getFileAttributeView(file, PosixFileAttributeView.class) == null) {
            throw new IOException("private key storage requires a POSIX filesystem with owner-only permissions");
        }
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(file);
        if (!permissions.contains(PosixFilePermission.OWNER_READ)
                || permissions.contains(PosixFilePermission.GROUP_READ)
                || permissions.contains(PosixFilePermission.GROUP_WRITE)
                || permissions.contains(PosixFilePermission.GROUP_EXECUTE)
                || permissions.contains(PosixFilePermission.OTHERS_READ)
                || permissions.contains(PosixFilePermission.OTHERS_WRITE)
                || permissions.contains(PosixFilePermission.OTHERS_EXECUTE)) {
            throw new IOException("private key file must be readable only by its owner: " + file);
        }
    }

    private static PrivateKey restorePrivate(byte[] encoded) throws IOException {
        try {
            return KeyFactory.getInstance(ALGORITHM).generatePrivate(new PKCS8EncodedKeySpec(encoded));
        } catch (GeneralSecurityException e) {
            throw new IOException("cannot read stored private key", e);
        }
    }

    private static boolean keyPairMatches(PrivateKey privateKey, OpaqueBytes encodedPublicKey) {
        try {
            Signature signer = Signature.getInstance(ALGORITHM);
            signer.initSign(privateKey);
            signer.update(INTEGRATION_PROBE);
            byte[] signature = signer.sign();
            return Ed25519.verify(encodedPublicKey, OpaqueBytes.of(signature), INTEGRATION_PROBE);
        } catch (GeneralSecurityException _) {
            return false;
        }
    }

    /**
     * The agent's key pair. {@code toString()} reports only the public half's length.
     */
    public static final class AgentIdentity {

        private final PrivateKey privateKey;
        private final OpaqueBytes publicKey;

        AgentIdentity(PrivateKey privateKey, OpaqueBytes publicKey) {
            this.privateKey = privateKey;
            this.publicKey = publicKey;
        }

        public PrivateKey privateKey() {
            return privateKey;
        }

        public OpaqueBytes publicKey() {
            return publicKey;
        }

        @Override
        public String toString() {
            return "AgentIdentity[" + publicKey + "]";
        }
    }
}
