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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class AgentKeyStoreTest {

    /**
     * The marker is written through a staging file and moved into place, so a crash cannot leave a
     * truncated marker that names no key - and a successful write leaves no staging debris behind.
     */
    @Test
    void theEnrollmentMarkerIsReplacedAtomicallyAndLeavesNoStagingFile(@TempDir Path dir) throws IOException {
        AgentKeyStore store = new AgentKeyStore(dir);
        AgentKeyStore.AgentIdentity identity = store.loadOrGenerate();

        store.markEnrolled(identity);

        assertTrue(store.isEnrolled(identity), "the marker names the key that was enrolled");
        try (Stream<Path> entries = Files.list(dir)) {
            assertFalse(
                    entries.anyMatch(path -> path.getFileName().toString().endsWith(".tmp")),
                    "a staging file left behind would be a second identity marker");
        }
        assertFalse(
                Files.readString(dir.resolve("agent-enrolled")).isBlank(),
                "the marker is never observable as an empty file");
    }

    @Test
    void generatedIdentitySurvivesAReload(@TempDir Path dir) throws IOException {
        AgentKeyStore.AgentIdentity first = new AgentKeyStore(dir).loadOrGenerate();
        AgentKeyStore.AgentIdentity second = new AgentKeyStore(dir).loadOrGenerate();

        assertEquals(first.publicKey(), second.publicKey(), "the same key must be reused across restarts");
        assertEquals(2, countFiles(dir), "exactly a private and a public file");
    }

    @Test
    void thePrivateKeyIsCreatedOwnerOnlyAndLeavesNoStagingFile(@TempDir Path dir) throws IOException {
        new AgentKeyStore(dir).loadOrGenerate();

        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(privateFile(dir));
        assertEquals(EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), permissions);
        try (Stream<Path> entries = Files.list(dir)) {
            assertFalse(entries.anyMatch(path -> path.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void aPrivateKeyReadableByOtherUsersIsRefused(@TempDir Path dir) throws IOException {
        AgentKeyStore store = new AgentKeyStore(dir);
        store.loadOrGenerate();
        Files.setPosixFilePermissions(
                privateFile(dir),
                EnumSet.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.GROUP_READ,
                        PosixFilePermission.OTHERS_READ));

        assertThrows(IOException.class, store::loadOrGenerate);
    }

    @Test
    void toStringNeverCarriesPrivateMaterial(@TempDir Path dir) throws IOException {
        AgentKeyStore.AgentIdentity identity = new AgentKeyStore(dir).loadOrGenerate();

        String printed = identity.toString();
        assertTrue(printed.contains("OpaqueBytes"), printed);
        for (Path file : files(dir)) {
            assertFalse(
                    printed.contains(
                            Files.readString(file).trim().replace("\r", "").replace("\n", "")),
                    "toString must not echo stored material");
        }
    }

    @Test
    void aSwappedPublicKeyIsRefusedRatherThanSilentlyRepaired(@TempDir Path dir) throws IOException {
        AgentKeyStore store = new AgentKeyStore(dir);
        store.loadOrGenerate();

        OpaqueBytes unrelated = Ed25519.encode(Ed25519.generate().getPublic());
        writePublic(dir, unrelated.toHex());

        assertThrows(IOException.class, () -> store.loadOrGenerate());
    }

    @Test
    void aHalfPresentIdentityIsRefusedNotRegenerated(@TempDir Path dir) throws IOException {
        AgentKeyStore store = new AgentKeyStore(dir);
        store.loadOrGenerate();

        Files.delete(privateFile(dir));

        assertThrows(
                IOException.class,
                () -> store.loadOrGenerate(),
                "regenerating here would silently change the agent's identity");
    }

    @Test
    void anEmptyPrivateFileFailsLoudly(@TempDir Path dir) throws IOException {
        AgentKeyStore store = new AgentKeyStore(dir);
        store.loadOrGenerate();

        Files.writeString(privateFile(dir), "");

        assertThrows(IOException.class, () -> store.loadOrGenerate());
    }

    /**
     * The shapes a damaged disk or a clumsy editor leaves behind, one row each: empty, prose, and
     * armor around bytes that are not a key. The refusal matters more than the reason — the agent's
     * identity must never be silently re-minted over a half-readable one.
     */
    static Stream<String> brokenPrivateFiles() {
        return Stream.of("", "not a pem", """
                -----BEGIN PRIVATE KEY-----
                Z2FyYmFnZQ==
                -----END PRIVATE KEY-----
                """);
    }

    @ParameterizedTest
    @MethodSource("brokenPrivateFiles")
    void aBrokenPrivateFileIsRefusedNotRegenerated(String contents, @TempDir Path dir) throws IOException {
        AgentKeyStore store = new AgentKeyStore(dir);
        store.loadOrGenerate();

        Files.writeString(privateFile(dir), contents);

        assertThrows(
                IOException.class,
                () -> store.loadOrGenerate(),
                "regenerating here would silently change the agent's identity");
    }

    /**
     * A private key that parses cleanly but belongs to another identity is the dangerous row: it is
     * well-formed armor with real key material inside, and accepting it would make the agent answer
     * challenges signed by a key the control plane has never enrolled.
     */
    @Test
    void aDifferentButWellFormedPrivateFileIsRefused(@TempDir Path dir, @TempDir Path otherDir) throws IOException {
        new AgentKeyStore(dir).loadOrGenerate();
        new AgentKeyStore(otherDir).loadOrGenerate();

        Files.writeString(privateFile(dir), Files.readString(privateFile(otherDir)));

        assertThrows(
                IOException.class,
                () -> new AgentKeyStore(dir).loadOrGenerate(),
                "a well-formed key from another identity must refuse exactly like garbage");
    }

    private static int countFiles(Path dir) throws IOException {
        return files(dir).size();
    }

    private static List<Path> files(Path dir) throws IOException {
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.filter(Files::isRegularFile).toList();
        }
    }

    private static Path privateFile(Path dir) throws IOException {
        return files(dir).stream()
                .filter(p -> p.getFileName().toString().contains("pkcs8"))
                .findFirst()
                .orElseThrow();
    }

    private static void writePublic(Path dir, String hex) throws IOException {
        Path publicFile = files(dir).stream()
                .filter(p -> p.getFileName().toString().endsWith(".pub"))
                .findFirst()
                .orElseThrow();
        Files.writeString(publicFile, hex);
    }
}
