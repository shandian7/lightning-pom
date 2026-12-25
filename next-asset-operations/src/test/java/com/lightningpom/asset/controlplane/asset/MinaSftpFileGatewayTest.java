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
package com.lightningpom.asset.controlplane.asset;

import static com.lightningpom.asset.core.asset.AssetFileGateway.Downloaded;
import static com.lightningpom.asset.core.asset.AssetFileGateway.Entry;
import static com.lightningpom.asset.core.asset.AssetFileGateway.ExtractReport;
import static com.lightningpom.asset.core.asset.AssetFileGateway.Listing;
import static com.lightningpom.asset.core.asset.AssetFileGateway.TextFile;
import static com.lightningpom.asset.core.asset.AssetFileGateway.Written;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.asset.AssetFileCapacityException;
import com.lightningpom.asset.core.asset.AssetFileConflictException;
import com.lightningpom.asset.core.asset.AssetFileGateway;
import com.lightningpom.asset.core.asset.AssetFileNotFoundException;
import com.lightningpom.asset.core.asset.AssetFilePartialOperationException;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.SealedSecret;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.server.session.ServerSession;
import org.apache.sshd.sftp.server.Handle;
import org.apache.sshd.sftp.server.SftpEventListener;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The SFTP port against a real SFTP server, not a mock.
 *
 * <p>The adapter's whole job is the translation - MINA exceptions into the port's two refusals, attributes into
 * mode/type, a link into a row that is never followed - and every one of those is a fact the server has to say.
 * A mock would be this class's own assumptions wearing a server's name.
 */
class MinaSftpFileGatewayTest {

    private static final String SECRET = "sftp-secret";

    @TempDir
    Path root;

    private SshServer server;
    private MinaSftpFileGateway gateway;
    private Asset asset;

    @BeforeEach
    void startAnSftpServer() throws IOException {
        Files.writeString(root.resolve("hello.txt"), "hello over sftp\n", StandardCharsets.UTF_8);
        Files.createDirectories(root.resolve("dir"));
        Files.writeString(root.resolve("dir/nested.txt"), "nested\n", StandardCharsets.UTF_8);
        Files.writeString(
                root.resolve("big.txt"), "a".repeat(AssetFileGateway.MAX_TEXT_BYTES + 1), StandardCharsets.UTF_8);
        Files.write(root.resolve("binary.bin"), new byte[] {'a', 0, 'b'});
        Files.createSymbolicLink(root.resolve("link.txt"), root.resolve("hello.txt"));

        startServer(new SftpSubsystemFactory());
    }

    /** The one server shape every case shares; the factory is the seam a case can refuse writes through. */
    private void startServer(SftpSubsystemFactory subsystem) throws IOException {
        server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(
                new SimpleGeneratorHostKeyProvider(Path.of("target/sftp-gateway-host-" + UUID.randomUUID() + ".ser")));
        server.setPasswordAuthenticator((username, password, session) -> SECRET.equals(password));
        server.setSubsystemFactories(List.of(subsystem));
        server.setFileSystemFactory(new VirtualFileSystemFactory(root));
        server.start();

        gateway = new MinaSftpFileGateway();
        Instant now = Instant.now();
        asset = new Asset(
                UUID.randomUUID(),
                TenantId.STANDALONE,
                "sftp-box",
                "127.0.0.1",
                server.getPort(),
                "sftp-user",
                AssetAuthType.PASSWORD,
                new SealedSecret("v1:unused-by-this-test", 1),
                null,
                null,
                now,
                "tester",
                now,
                "tester");
    }

    @AfterEach
    void stopTheSftpServer() throws IOException {
        // P-4 pools the adapter's authenticated sessions for a short window, so the test's tear-down is now the
        // owner that closes them; without this the real SSH client threads outlive the server they talked to.
        if (gateway != null) {
            gateway.close();
        }
        if (server != null) {
            server.stop(true);
        }
    }

    /**
     * P-4's adapter-level witness: two calls in a row cost one authenticated session, not two. The pool test proves
     * the reuse itself; this proves the facade actually leases through it.
     */
    @Test
    void twoCallsWithinTheIdleWindowLeaveOneAuthenticatedSessionPooled() throws Exception {
        gateway.list(asset, AssetCredentials.password(SECRET), "/");
        gateway.readText(asset, AssetCredentials.password(SECRET), "/hello.txt");

        assertEquals(
                1,
                pool(gateway).idleCount(),
                "the second request reused the first one's session instead of paying for another handshake");
    }

    @Test
    void theRootListsDirectoriesFirstAndEveryTypeWithoutFollowingALink() {
        Listing listing = gateway.list(asset, AssetCredentials.password(SECRET), "/");

        assertEquals("/", listing.path());
        assertNull(listing.parent());
        List<String> names = listing.entries().stream().map(Entry::name).toList();
        assertEquals(List.of("dir", "big.txt", "binary.bin", "hello.txt", "link.txt"), names);

        Entry hello = entry(listing, "hello.txt");
        assertEquals("FILE", hello.type());
        assertTrue(hello.editable());
        assertNotNull(hello.mode(), "the server reports permissions, so the listing has a mode");
        assertFalse(hello.mode().charAt(0) == '7', "a test file is not world-rwx: " + hello.mode());
        assertNotNull(hello.owner(), "the server reports an owner, which is what the operator reads");
        assertNotNull(hello.group(), "the server reports a group");

        Entry link = entry(listing, "link.txt");
        assertEquals("LINK", link.type());
        assertFalse(link.editable());
        assertNotNull(link.link());
        assertTrue(link.link().endsWith("hello.txt"), link.link());
    }

    @Test
    void aSubdirectoryKnowsItsParentAndAPathThatIsAFileIsRefused() {
        Listing listing = gateway.list(asset, AssetCredentials.password(SECRET), "/dir/");

        assertEquals("/dir", listing.path());
        assertEquals("/", listing.parent());
        assertEquals(
                List.of("nested.txt"),
                listing.entries().stream().map(Entry::name).toList());

        IllegalArgumentException notADirectory = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.list(asset, AssetCredentials.password(SECRET), "/hello.txt"));
        assertTrue(notADirectory.getMessage().contains("not a directory"), notADirectory.getMessage());
    }

    /**
     * A directory is a page, and a page has a size. The cap is refused rather than truncated: a listing that
     * silently stopped at the ceiling would describe a directory that is smaller than it is, which is the one
     * reading a browser must not be given. The boundary is exercised with a small cap on a real server so the
     * test does not have to materialize ten thousand files; the deployment's own number is pinned beside it.
     */
    @Test
    void aListingAtTheEntryCapIsAPageAndOneOverItIsRefused() throws Exception {
        Files.createDirectories(root.resolve("capped"));
        for (int index = 0; index < 3; index++) {
            Files.writeString(root.resolve("capped/entry-" + index + ".txt"), "x", StandardCharsets.UTF_8);
        }

        MinaSftpFileGateway exact = new MinaSftpFileGateway(2, AssetFileGateway.DEFAULT_STAGING_BYTES, 3);
        assertEquals(
                3,
                exact.list(asset, AssetCredentials.password(SECRET), "/capped")
                        .entries()
                        .size(),
                "a directory holding exactly the cap is still a page");

        MinaSftpFileGateway bounded = new MinaSftpFileGateway(2, AssetFileGateway.DEFAULT_STAGING_BYTES, 2);
        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> bounded.list(asset, AssetCredentials.password(SECRET), "/capped"));
        assertTrue(refused.getMessage().contains("more than 2 entries"), refused.getMessage());
        assertTrue(refused.getMessage().contains("narrower path"), refused.getMessage());
        assertEquals(10_000, MinaSftpFileGateway.MAX_ENTRIES, "the deployment's listing cap is the policy number");
    }

    @Test
    void readingTextReturnsTheBodyAndItsDigest() throws Exception {
        TextFile file = gateway.readText(asset, AssetCredentials.password(SECRET), "/hello.txt");

        assertEquals("/hello.txt", file.path());
        assertEquals("hello over sftp\n", file.content());
        assertEquals("hello over sftp\n".getBytes(StandardCharsets.UTF_8).length, file.size());
        assertEquals(hex("hello over sftp\n".getBytes(StandardCharsets.UTF_8)), file.sha256());
        assertNotNull(file.mode());
        assertNotNull(file.mtime());
    }

    @Test
    void theTextRulesRefuseLargeBinaryAndLinkedFilesByReason() {
        IllegalArgumentException tooLarge = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.readText(asset, AssetCredentials.password(SECRET), "/big.txt"));
        assertTrue(tooLarge.getMessage().contains("download it instead"), tooLarge.getMessage());

        IllegalArgumentException binary = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.readText(asset, AssetCredentials.password(SECRET), "/binary.bin"));
        assertTrue(binary.getMessage().contains("NUL"), binary.getMessage());

        IllegalArgumentException linked = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.readText(asset, AssetCredentials.password(SECRET), "/link.txt"));
        assertTrue(linked.getMessage().contains("symbolic link"), linked.getMessage());
    }

    @Test
    void aDownloadCopiesTheBytesAndMeasuresThem() throws Exception {
        Path destination = Files.createTempFile("sftp-download", ".bin");

        Downloaded downloaded = gateway.download(asset, AssetCredentials.password(SECRET), "/hello.txt", destination);

        byte[] expected = "hello over sftp\n".getBytes(StandardCharsets.UTF_8);
        assertEquals(expected.length, downloaded.size());
        assertEquals(hex(expected), downloaded.sha256());
        assertEquals("hello over sftp\n", Files.readString(destination, StandardCharsets.UTF_8));
        Files.deleteIfExists(destination);
    }

    @Test
    void aMissingPathIsItsOwnRefusalAndAPathThatIsNotAbsoluteIsRefusedBeforeTheWire() {
        assertThrows(
                AssetFileNotFoundException.class,
                () -> gateway.list(asset, AssetCredentials.password(SECRET), "/no-such-directory"));
        assertThrows(
                AssetFileNotFoundException.class,
                () -> gateway.readText(asset, AssetCredentials.password(SECRET), "/no-such-file.txt"));

        IllegalArgumentException relative = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.list(asset, AssetCredentials.password(SECRET), "relative/path"));
        assertTrue(relative.getMessage().contains("absolute"), relative.getMessage());
    }

    @Test
    void aTextWriteIsPinnedToTheDigestTheEditorRead() throws Exception {
        TextFile before = gateway.readText(asset, AssetCredentials.password(SECRET), "/hello.txt");

        Written written =
                gateway.writeText(asset, AssetCredentials.password(SECRET), "/hello.txt", "changed\n", before.sha256());

        assertEquals("/hello.txt", written.path());
        assertEquals(
                "changed\n",
                gateway.readText(asset, AssetCredentials.password(SECRET), "/hello.txt")
                        .content());
        AssetFileConflictException stale = assertThrows(
                AssetFileConflictException.class,
                () -> gateway.writeText(
                        asset, AssetCredentials.password(SECRET), "/hello.txt", "again\n", before.sha256()));
        assertTrue(stale.getMessage().contains("read it again"), stale.getMessage());
        assertEquals("changed\n", Files.readString(root.resolve("hello.txt"), StandardCharsets.UTF_8));

        assertThrows(
                IllegalArgumentException.class,
                () -> gateway.writeText(asset, AssetCredentials.password(SECRET), "/link.txt", "x\n", "0".repeat(64)));
        assertThrows(
                IllegalArgumentException.class,
                () -> gateway.writeText(asset, AssetCredentials.password(SECRET), "/hello.txt", "x\n", "not-a-digest"));
    }

    @Test
    void anUploadWillNotReplaceWithoutBeingAskedAndCreatesTheFile() throws Exception {
        Path source = Files.createTempFile("sftp-upload", ".txt");
        Files.writeString(source, "uploaded\n", StandardCharsets.UTF_8);

        Written written = gateway.upload(asset, AssetCredentials.password(SECRET), "/uploaded.txt", source, false);
        assertEquals("uploaded\n", Files.readString(root.resolve("uploaded.txt"), StandardCharsets.UTF_8));
        assertEquals("uploaded\n".getBytes(StandardCharsets.UTF_8).length, written.size());

        AssetFileConflictException exists = assertThrows(
                AssetFileConflictException.class,
                () -> gateway.upload(asset, AssetCredentials.password(SECRET), "/uploaded.txt", source, false));
        assertTrue(exists.getMessage().contains("already exists"), exists.getMessage());

        Files.writeString(source, "replaced\n", StandardCharsets.UTF_8);
        gateway.upload(asset, AssetCredentials.password(SECRET), "/uploaded.txt", source, true);
        assertEquals("replaced\n", Files.readString(root.resolve("uploaded.txt"), StandardCharsets.UTF_8));
        Files.deleteIfExists(source);
    }

    @Test
    void mkdirRenameAndDeleteRefuseRootsAndExistingNamesAndNeverFollowALink() throws Exception {
        gateway.mkdir(asset, AssetCredentials.password(SECRET), "/newdir");
        assertTrue(Files.isDirectory(root.resolve("newdir")));
        assertThrows(
                AssetFileConflictException.class,
                () -> gateway.mkdir(asset, AssetCredentials.password(SECRET), "/newdir"));

        gateway.rename(asset, AssetCredentials.password(SECRET), "/newdir", "renamed");
        assertTrue(Files.isDirectory(root.resolve("renamed")));
        assertThrows(
                AssetFileConflictException.class,
                () -> gateway.rename(asset, AssetCredentials.password(SECRET), "/renamed", "hello.txt"));
        assertThrows(
                IllegalArgumentException.class,
                () -> gateway.rename(asset, AssetCredentials.password(SECRET), "/renamed", "a/b"));

        Files.writeString(root.resolve("renamed/inside.txt"), "inside\n", StandardCharsets.UTF_8);
        Files.createSymbolicLink(root.resolve("renamed/escape"), root.resolve("hello.txt"));
        Files.createSymbolicLink(root.resolve("renamed/escape-dir"), root.resolve("dir"));
        assertThrows(
                IllegalArgumentException.class,
                () -> gateway.delete(asset, AssetCredentials.password(SECRET), "/renamed", false));

        gateway.delete(asset, AssetCredentials.password(SECRET), "/renamed", true);
        assertFalse(Files.exists(root.resolve("renamed")));
        assertTrue(Files.exists(root.resolve("hello.txt")), "the file link was unlinked, not followed");
        assertTrue(Files.exists(root.resolve("dir/nested.txt")), "the directory link was unlinked, not traversed");

        assertThrows(
                IllegalArgumentException.class,
                () -> gateway.delete(asset, AssetCredentials.password(SECRET), "/", true));
    }

    @Test
    void chmodReplacesTheBitsAndRefusesTheRootALinkAndAWiderRange() throws Exception {
        gateway.chmod(asset, AssetCredentials.password(SECRET), "/hello.txt", 0600);
        assertEquals(
                "0600",
                entry(gateway.list(asset, AssetCredentials.password(SECRET), "/"), "hello.txt")
                        .mode());

        IllegalArgumentException root = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.chmod(asset, AssetCredentials.password(SECRET), "/", 0644));
        assertTrue(root.getMessage().contains("root"), root.getMessage());

        IllegalArgumentException link = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.chmod(asset, AssetCredentials.password(SECRET), "/link.txt", 0600));
        assertTrue(link.getMessage().contains("symbolic link"), link.getMessage());
        assertEquals(
                "0600",
                entry(gateway.list(asset, AssetCredentials.password(SECRET), "/"), "hello.txt")
                        .mode(),
                "the link's target was not chmod-ed behind the caller's back");

        assertThrows(
                IllegalArgumentException.class,
                () -> gateway.chmod(asset, AssetCredentials.password(SECRET), "/hello.txt", 0777 + 1));
        assertThrows(
                AssetFileNotFoundException.class,
                () -> gateway.chmod(asset, AssetCredentials.password(SECRET), "/no-such-file", 0644));

        gateway.chmod(asset, AssetCredentials.password(SECRET), "/dir", 0750);
        assertEquals(
                "0750",
                entry(gateway.list(asset, AssetCredentials.password(SECRET), "/"), "dir")
                        .mode());
    }

    @Test
    void extractingAZipLandsFilesAndEveryExistingDestinationIsAConflictUnlessReplaced() throws Exception {
        writeZip(root.resolve("bundle.zip"), Map.of("a.txt", "alpha", "nested/b.txt", "beta"));
        Files.createDirectories(root.resolve("unpacked"));

        ExtractReport report =
                gateway.extract(asset, AssetCredentials.password(SECRET), "/bundle.zip", "/unpacked", false);
        assertEquals(2, report.files());
        assertEquals(9, report.bytes());
        assertEquals("alpha", Files.readString(root.resolve("unpacked/a.txt")));
        assertEquals("beta", Files.readString(root.resolve("unpacked/nested/b.txt")));

        assertThrows(
                AssetFileConflictException.class,
                () -> gateway.extract(asset, AssetCredentials.password(SECRET), "/bundle.zip", "/unpacked", false));
        ExtractReport replaced =
                gateway.extract(asset, AssetCredentials.password(SECRET), "/bundle.zip", "/unpacked", true);
        assertEquals(2, replaced.files());
    }

    @Test
    void aFileThatIsNotTheArchiveItsNameClaimsIsABadRequest() throws Exception {
        Files.writeString(root.resolve("broken.zip"), "this is not a zip", StandardCharsets.UTF_8);

        IllegalArgumentException broken = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.extract(asset, AssetCredentials.password(SECRET), "/broken.zip", "/dir", false));
        assertTrue(
                broken.getMessage().contains("holds no entries")
                        || broken.getMessage().contains("not a readable"),
                broken.getMessage());
    }

    @Test
    void anArchiveWithMoreThanTenThousandEntriesIsRefusedBeforeAnythingIsUploaded() throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(root.resolve("many.zip")))) {
            for (int index = 0; index <= 10_000; index++) {
                zip.putNextEntry(new ZipEntry("e" + index));
                zip.closeEntry();
            }
        }

        IllegalArgumentException many = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.extract(asset, AssetCredentials.password(SECRET), "/many.zip", "/dir", false));
        assertTrue(many.getMessage().contains("10000"), many.getMessage());
        assertFalse(Files.exists(root.resolve("dir/e0")), "nothing may be uploaded before the cap refuses");
    }

    @Test
    void aTarGzIsAcceptedAndASlipOrALinkRefusesTheWholeArchive() throws Exception {
        writeTgz(root.resolve("good.tgz"), "nested/b.txt", "beta");
        gateway.extract(asset, AssetCredentials.password(SECRET), "/good.tgz", "/dir", false);
        assertEquals("beta", Files.readString(root.resolve("dir/nested/b.txt")));

        writeZip(root.resolve("slip.zip"), Map.of("../escape.txt", "bad"));
        IllegalArgumentException slip = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.extract(asset, AssetCredentials.password(SECRET), "/slip.zip", "/dir", false));
        assertTrue(slip.getMessage().contains("escapes"), slip.getMessage());
        assertFalse(Files.exists(root.resolve("escape.txt")), "nothing may land outside the target");

        writeTgzLink(root.resolve("link.tgz"), "inside/link", "hello.txt");
        IllegalArgumentException link = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.extract(asset, AssetCredentials.password(SECRET), "/link.tgz", "/dir", false));
        assertTrue(link.getMessage().contains("special entry"), link.getMessage());
    }

    /**
     * Every name shape the extractor refuses, refused before the remote side sees anything. A Windows control
     * plane is the reason a colon is on the list: {@code C:/evil} resolves to an absolute path there, and
     * {@code C:evil} is drive-relative, so neither needs a {@code ..} to leave the staging directory.
     */
    @Test
    void anArchiveEntryThatNamesADriveAbsolutePathLineBreakOrDeepTreeIsRefusedBeforeUpload() throws Exception {
        Files.createDirectories(root.resolve("names"));

        writeZip(root.resolve("drive.zip"), Map.of("C:/evil.txt", "bad"));
        IllegalArgumentException drive = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.extract(asset, AssetCredentials.password(SECRET), "/drive.zip", "/names", false));
        assertTrue(drive.getMessage().contains("colon"), drive.getMessage());

        writeZip(root.resolve("absolute.zip"), Map.of("/abs.txt", "bad"));
        IllegalArgumentException absolute = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.extract(asset, AssetCredentials.password(SECRET), "/absolute.zip", "/names", false));
        assertTrue(absolute.getMessage().contains("absolute"), absolute.getMessage());

        writeZip(root.resolve("newline.zip"), Map.of("line\nbreak.txt", "bad"));
        IllegalArgumentException newline = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.extract(asset, AssetCredentials.password(SECRET), "/newline.zip", "/names", false));
        assertTrue(newline.getMessage().contains("line break"), newline.getMessage());

        String deep = String.join("/", Collections.nCopies(65, "d")) + "/x.txt";
        writeZip(root.resolve("deep.zip"), Map.of(deep, "bad"));
        IllegalArgumentException depth = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.extract(asset, AssetCredentials.password(SECRET), "/deep.zip", "/names", false));
        assertTrue(depth.getMessage().contains("64"), depth.getMessage());

        assertFalse(
                Files.exists(root.resolve("names/abs.txt")), "nothing may be uploaded before the name rules refuse");
        assertFalse(Files.exists(root.resolve("evil.txt")), "nothing may land outside the target");
    }

    /**
     * The read-back invariant in the other direction: the compressor applies the extractor's name rules, so a
     * POSIX file the platform would refuse to extract is refused as input rather than packed into an archive this
     * platform cannot open.
     */
    @Test
    void aNameTheExtractorRefusesIsNotProducedByTheCompressor() throws Exception {
        Files.writeString(root.resolve("a:b.txt"), "x", StandardCharsets.UTF_8);

        IllegalArgumentException colon = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.compress(
                        asset, AssetCredentials.password(SECRET), List.of("/a:b.txt"), "/colon.zip", false));
        assertTrue(colon.getMessage().contains("colon"), colon.getMessage());
        assertFalse(Files.exists(root.resolve("colon.zip")), "no archive is written for a name it cannot read back");
    }

    /** What the compressor writes is what the extractor reads: the two halves share one name vocabulary. */
    /** A zip's Unix mode can say "this entry is a link"; extraction must see that before it writes anything. */
    @Test
    void aZipSymlinkIsRefusedBeforeAnythingIsUploaded() throws Exception {
        writeZipSymlink(root.resolve("symlink.zip"), "link", "/etc/passwd");
        Files.createDirectories(root.resolve("symlink-out"));

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.extract(asset, AssetCredentials.password(SECRET), "/symlink.zip", "/symlink-out", false));

        assertTrue(refused.getMessage().contains("symbolic link"), refused.getMessage());
        assertFalse(Files.exists(root.resolve("symlink-out/link")));
    }

    /**
     * The remote half-state is real: when the server refuses the second write, the first file stays on the
     * host and the failure carries the count of what landed. The refusal comes from the server's own listener,
     * so the adapter is translating a real SFTP error rather than a mock's assumption.
     */
    @Test
    void anUploadThatFailsMidwayReportsHowManyFilesLanded() throws Exception {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("a.txt", "first");
        entries.put("b.txt", "second");
        writeZip(root.resolve("partial.zip"), entries);
        Files.createDirectories(root.resolve("partial-out"));

        server.stop(true);
        SftpSubsystemFactory refusing = new SftpSubsystemFactory();
        refusing.addSftpEventListener(new SftpEventListener() {
            @Override
            public void opening(ServerSession session, String remoteHandle, Handle handle) throws IOException {
                Path file = handle.getFile();
                if ("b.txt".equals(file.getFileName().toString())
                        && file.getParent() != null
                        && "partial-out".equals(file.getParent().getFileName().toString())) {
                    throw new IOException("this test's server refuses the second write");
                }
            }
        });
        startServer(refusing);

        AssetFilePartialOperationException partial = assertThrows(
                AssetFilePartialOperationException.class,
                () -> gateway.extract(asset, AssetCredentials.password(SECRET), "/partial.zip", "/partial-out", false));

        assertEquals(1, partial.completed());
        assertEquals("first", Files.readString(root.resolve("partial-out/a.txt")));
        assertFalse(Files.exists(root.resolve("partial-out/b.txt")), "the refused write lands nothing");
    }

    @Test
    void aBackslashEntryIsRefusedByName() throws Exception {
        writeTgz(root.resolve("backslash.tgz"), "dir\\evil.txt", "bad");
        Files.createDirectories(root.resolve("backslash-out"));

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.extract(
                        asset, AssetCredentials.password(SECRET), "/backslash.tgz", "/backslash-out", false));

        assertTrue(refused.getMessage().contains("backslash"), refused.getMessage());
    }

    /** {@code replace=true} may replace a regular file; a link at that name is refused instead of followed. */
    @Test
    void replacingALinkIsRefusedEvenWhenReplaceWasAsked() throws Exception {
        writeZip(root.resolve("replace.zip"), Map.of("target.txt", "replacement"));
        Files.createDirectories(root.resolve("replace-out"));
        Files.createSymbolicLink(root.resolve("replace-out/target.txt"), root.resolve("hello.txt"));

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.extract(asset, AssetCredentials.password(SECRET), "/replace.zip", "/replace-out", true));

        assertTrue(refused.getMessage().contains("regular file"), refused.getMessage());
        assertEquals(
                "hello over sftp\n",
                Files.readString(root.resolve("hello.txt")),
                "the link's destination was not written through");
    }

    @Test
    void whatTheCompressorWritesTheExtractorReadsBack() throws Exception {
        Files.createDirectories(root.resolve("round/nested"));
        Files.writeString(root.resolve("round/nested/b.txt"), "beta", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("round/a.txt"), "alpha", StandardCharsets.UTF_8);

        gateway.compress(asset, AssetCredentials.password(SECRET), List.of("/round"), "/round.zip", false);
        Files.createDirectories(root.resolve("round-out"));
        ExtractReport report =
                gateway.extract(asset, AssetCredentials.password(SECRET), "/round.zip", "/round-out", false);

        assertEquals(2, report.files());
        assertEquals("alpha", Files.readString(root.resolve("round-out/round/a.txt")));
        assertEquals("beta", Files.readString(root.resolve("round-out/round/nested/b.txt")));
    }

    /**
     * 64 MiB is the extractor's door, so it is the compressor's ceiling: a product larger than that would be a
     * file the file manager itself cannot open. The bytes are random because a compressible payload would not
     * reach the ceiling.
     */
    @Test
    void aCompressedProductThatTheExtractorWouldRefuseIsRefusedBeforeTheRemoteWrite() throws Exception {
        byte[] payload = new byte[70 * 1024 * 1024];
        new Random(7).nextBytes(payload);
        Files.write(root.resolve("large.bin"), payload);

        IllegalArgumentException tooLarge = assertThrows(
                IllegalArgumentException.class,
                () -> gateway.compress(
                        asset, AssetCredentials.password(SECRET), List.of("/large.bin"), "/large.zip", false));
        assertTrue(tooLarge.getMessage().contains("could not be read back"), tooLarge.getMessage());
        assertFalse(Files.exists(root.resolve("large.zip")), "nothing is written when the product is unreadable");
    }

    /**
     * The shared staging ceiling is what stops one account from filling the control plane's temporary disk. The
     * archive is tiny (zeros compress); what crosses the ceiling is the expansion, which is exactly the shape a
     * zip bomb uses.
     */
    @Test
    void theStagingCeilingRefusesAnExpansionThatWouldFillTheDisk() throws Exception {
        MinaSftpFileGateway bounded = new MinaSftpFileGateway(2, AssetFileGateway.MAX_ARCHIVE_BYTES);
        Files.createDirectories(root.resolve("bounded"));
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(root.resolve("expands.zip")))) {
            zip.putNextEntry(new ZipEntry("big.bin"));
            byte[] zeros = new byte[8_192];
            for (int block = 0; block < 70 * 1024 / 8; block++) {
                zip.write(zeros);
            }
            zip.closeEntry();
        }

        AssetFileCapacityException refused = assertThrows(
                AssetFileCapacityException.class,
                () -> bounded.extract(asset, AssetCredentials.password(SECRET), "/expands.zip", "/bounded", false));
        assertTrue(refused.getMessage().contains("ceiling"), refused.getMessage());
        assertFalse(Files.exists(root.resolve("bounded/big.bin")), "a refused expansion lands nothing");
    }

    /**
     * The concurrency witness: with both slots held, a third request is refused in the request thread rather than
     * queued behind somebody else's multi-minute extraction. The semaphore is drained directly so the test does not
     * depend on how long an archive happens to take.
     */
    @Test
    void everyArchiveSlotTakenRefusesAnotherOperationWithoutQueueing() throws Exception {
        Semaphore slots = budget(gateway).slots();
        slots.acquire(AssetFileGateway.DEFAULT_MAX_CONCURRENT_ARCHIVES);
        try {
            long started = System.nanoTime();
            AssetFileCapacityException refused = assertThrows(
                    AssetFileCapacityException.class,
                    () -> gateway.extract(asset, AssetCredentials.password(SECRET), "/hello.txt", "/dir", false));
            long millis = (System.nanoTime() - started) / 1_000_000;

            assertTrue(refused.getMessage().contains("maximum number"), refused.getMessage());
            assertTrue(millis < 2_000, "the refusal is immediate, not a queue: " + millis + "ms");
        } finally {
            slots.release(AssetFileGateway.DEFAULT_MAX_CONCURRENT_ARCHIVES);
        }
    }

    /** A finished operation gives both the slot and every staged byte back - including the failure path. */
    @Test
    void aFinishedArchiveReturnsItsSlotAndItsBytes() throws Exception {
        writeZip(root.resolve("small.zip"), Map.of("a.txt", "alpha"));
        Files.createDirectories(root.resolve("small"));

        gateway.extract(asset, AssetCredentials.password(SECRET), "/small.zip", "/small", false);

        Semaphore slots = budget(gateway).slots();
        AtomicLong staged = budget(gateway).stagedBytes();
        assertEquals(AssetFileGateway.DEFAULT_MAX_CONCURRENT_ARCHIVES, slots.availablePermits(), "the slot came back");
        assertEquals(0, staged.get(), "every staged byte was returned");
    }

    @Test
    void compressingSelectionWritesAZipRelativeToItsParentAndRefusesEscapeShapes() throws Exception {
        Files.createDirectories(root.resolve("empty"));
        Files.createDirectories(root.resolve("links"));
        Files.createSymbolicLink(root.resolve("links/inside"), root.resolve("hello.txt"));
        Files.writeString(root.resolve("back\\slash.txt"), "x", StandardCharsets.UTF_8);

        Written written = gateway.compress(
                asset, AssetCredentials.password(SECRET), List.of("/hello.txt", "/dir", "/empty"), "/pack.zip", false);
        assertEquals("/pack.zip", written.path());
        assertTrue(written.size() > 0);
        assertEquals(64, written.sha256().length());

        Map<String, String> entries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(root.resolve("pack.zip")))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries.put(
                        entry.getName(),
                        entry.isDirectory() ? "" : new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        assertTrue(entries.containsKey("hello.txt"), entries.keySet().toString());
        assertTrue(entries.containsKey("dir/"), entries.keySet().toString());
        assertTrue(entries.containsKey("dir/nested.txt"), entries.keySet().toString());
        assertTrue(entries.containsKey("empty/"), entries.keySet().toString());
        assertEquals("hello over sftp\n", entries.get("hello.txt"));

        assertThrows(
                AssetFileConflictException.class,
                () -> gateway.compress(
                        asset, AssetCredentials.password(SECRET), List.of("/hello.txt"), "/pack.zip", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> gateway.compress(
                        asset, AssetCredentials.password(SECRET), List.of("/pack.zip"), "/pack.zip", true));
        assertThrows(
                IllegalArgumentException.class,
                () -> gateway.compress(
                        asset, AssetCredentials.password(SECRET), List.of("/dir"), "/dir/self.zip", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> gateway.compress(
                        asset, AssetCredentials.password(SECRET), List.of("/hello.txt"), "/dir/out.zip", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> gateway.compress(
                        asset, AssetCredentials.password(SECRET), List.of("/link.txt"), "/link.zip", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> gateway.compress(
                        asset, AssetCredentials.password(SECRET), List.of("/links"), "/links.zip", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> gateway.compress(
                        asset, AssetCredentials.password(SECRET), List.of("/back\\slash.txt"), "/back.zip", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> gateway.compress(
                        asset, AssetCredentials.password(SECRET), List.of("/hello.txt"), "/pack.tar", false));
    }

    private static void writeZip(Path file, Map<String, String> entries) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
    }

    private static void writeZipSymlink(Path file, String name, String target) throws IOException {
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(file.toFile())) {
            ZipArchiveEntry entry = new ZipArchiveEntry(name);
            entry.setUnixMode(0120777);
            byte[] bytes = target.getBytes(StandardCharsets.UTF_8);
            entry.setSize(bytes.length);
            zip.putArchiveEntry(entry);
            zip.write(bytes);
            zip.closeArchiveEntry();
        }
    }

    private static void writeTgz(Path file, String name, String content) throws IOException {
        try (OutputStream raw = Files.newOutputStream(file);
                GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(raw);
                TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            TarArchiveEntry entry = new TarArchiveEntry(name);
            entry.setSize(bytes.length);
            tar.putArchiveEntry(entry);
            tar.write(bytes);
            tar.closeArchiveEntry();
        }
    }

    private static void writeTgzLink(Path file, String name, String target) throws IOException {
        try (OutputStream raw = Files.newOutputStream(file);
                GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(raw);
                TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            TarArchiveEntry entry = new TarArchiveEntry(name, TarConstants.LF_SYMLINK);
            entry.setLinkName(target);
            tar.putArchiveEntry(entry);
            tar.closeArchiveEntry();
        }
    }

    /** The capacity counters are not part of the port; the test reads them where the adapter keeps them. */
    private static SftpArchiveBudget budget(MinaSftpFileGateway gateway) throws Exception {
        Field field = MinaSftpFileGateway.class.getDeclaredField("archives");
        field.setAccessible(true);
        return (SftpArchiveBudget) field.get(gateway);
    }

    /** The connection pool is not part of the port either; P-4's witness reads its idle size. */
    private static SftpSessionPool pool(MinaSftpFileGateway gateway) throws Exception {
        Field field = MinaSftpFileGateway.class.getDeclaredField("sessions");
        field.setAccessible(true);
        return (SftpSessionPool) field.get(gateway);
    }

    private static Entry entry(Listing listing, String name) {
        return listing.entries().stream()
                .filter(entry -> entry.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError(name + " missing from " + listing.entries()));
    }

    private static String hex(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder out = new StringBuilder();
        for (byte value : digest) {
            out.append(String.format("%02x", value));
        }
        return out.toString();
    }
}
