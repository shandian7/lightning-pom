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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.session.transfer.FileRejectedException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The one guard on the agent that has to hold against a hostile or merely careless peer.
 *
 * <p>The table below is not hypothetical decoration: every rejected shape is something the old LightningPom let
 * through to a {@code File} — an absolute path into {@code FileUtil.move}, a {@code pathSafe} call that had
 * been commented out, a {@code checkSlip} anchored to the temp directory instead of the managed one.
 */
class FileRootsTest {

    private static final long LIMIT = 1_024L;

    @TempDir
    Path dir;

    private Path root;
    private FileRoots roots;

    @BeforeEach
    void exposeOneRoot() throws IOException {
        root = dir.resolve("exposed");
        Files.createDirectories(root.resolve("apps"));
        roots = FileRoots.parse("apps=" + root, LIMIT);
    }

    @Test
    void aPathInsideTheRootIsAccepted() throws IOException {
        Files.writeString(root.resolve("apps/app.jar"), "bytes");

        assertEquals(root.resolve("apps/app.jar"), roots.resolveForRead("apps", "apps/app.jar"));
        assertEquals(root.resolve("apps/new.jar"), roots.resolveForWrite("apps", "apps/new.jar", 10));
    }

    @Test
    void aDotSegmentIsHarmlessAndStaysInside() {
        assertEquals(root.resolve("apps/new.jar"), roots.resolveForWrite("apps", "./apps/./new.jar", 10));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "/etc/passwd",
                "C:\\Windows\\system32\\config",
                "\\\\fileserver\\share\\a.txt",
                "../escape.txt",
                "apps/../../escape.txt",
                "apps/../secret.txt",
                "apps//double.txt",
                "apps/trailing.txt/",
                ".",
                "apps/\u0000nul.txt",
                "apps/newline\n.txt",
                "   "
            })
    void shapesThatCouldLeaveTheRootAreRejected(String relative) {
        FileRejectedException failure =
                assertThrows(FileRejectedException.class, () -> roots.resolveForWrite("apps", relative, 10));
        assertTrue(failure.getMessage() != null && !failure.getMessage().isBlank(), "every rejection names a rule");
    }

    /**
     * The old {@code a/../b} class of bypass: whoever normalises before comparing has to still catch it, so
     * the literal {@code ..} check and the containment check are deliberately redundant.
     */
    @Test
    void aClimbThatResolvesBackInsideIsStillRefused() {
        assertThrows(FileRejectedException.class, () -> roots.resolveForWrite("apps", "apps/x/../../y.txt", 10));
    }

    @Test
    void anUnknownRootIdIsRejectedAndSaysWhatExists() {
        FileRejectedException failure =
                assertThrows(FileRejectedException.class, () -> roots.resolveForWrite("shadow", "apps/a.txt", 10));
        assertTrue(failure.getMessage().contains("[apps]"), failure.getMessage());
    }

    @Test
    void aMachineWithNoRootsHasFileTransferOff() {
        FileRoots none = FileRoots.disabled();
        assertFalse(none.enabled());
        FileRejectedException failure =
                assertThrows(FileRejectedException.class, () -> none.resolveForWrite("apps", "apps/a.txt", 10));
        assertTrue(failure.getMessage().contains("file transfer is off"), failure.getMessage());
    }

    @Test
    void aSymbolicLinkReachingOutsideTheRootIsNotAPathInsideIt() throws IOException {
        Path outside = Files.createDirectories(dir.resolve("outside"));
        symlink(root.resolve("link"), outside);
        Files.writeString(outside.resolve("victim.txt"), "do not touch");

        assertThrows(FileRejectedException.class, () -> roots.resolveForWrite("apps", "link/new.txt", 10));
        assertThrows(FileRejectedException.class, () -> roots.resolveForRead("apps", "link/victim.txt"));
    }

    @Test
    void aLinkInsideTheRootPointingInsideTheRootIsFine() throws IOException {
        Files.writeString(root.resolve("apps/real.txt"), "content");
        symlink(root.resolve("alias"), root.resolve("apps"));

        Path resolved = roots.resolveForRead("apps", "alias/real.txt");
        assertEquals(
                root.resolve("alias/real.txt"),
                resolved,
                "the answer stays under the configured root instead of becoming its real path");
        assertEquals("content", Files.readString(resolved), "and the link still carries the bytes");
    }

    /**
     * A Windows runner may lack the privilege to create a symlink; that filesystem cannot show the shape
     * these cases assert, so the case steps aside visibly instead of failing on a setup limitation.
     */
    private static void symlink(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException noLinks) {
            Assumptions.assumeTrue(false, "this filesystem cannot create symbolic links: " + noLinks);
        }
    }

    @Test
    void declaredSizeIsCheckedBeforeAnyByteIsAccepted() {
        FileRejectedException tooBig = assertThrows(
                FileRejectedException.class, () -> roots.resolveForWrite("apps", "apps/big.bin", LIMIT + 1));
        assertTrue(tooBig.getMessage().contains("1025"), tooBig.getMessage());
        assertThrows(FileRejectedException.class, () -> roots.resolveForWrite("apps", "apps/neg.bin", -1));
    }

    @Test
    void readingADirectoryOrAMissingFileIsRefused() throws IOException {
        assertThrows(FileRejectedException.class, () -> roots.resolveForRead("apps", "apps"));
        assertThrows(FileRejectedException.class, () -> roots.resolveForRead("apps", "apps/gone.txt"));
    }

    /**
     * A write may not invent a directory: the tree the operator exposed is the tree that gets used.
     */
    /**
     * A re-upload overwrites an existing file, so the existing target must resolve. The first version of the
     * walk started at the target and stopped there, mistaking "the file is already here" for "the directory
     * is missing" — the end-to-end push test caught it, this pins it.
     */
    @Test
    void anExistingRegularTargetStillResolvesForWriting() throws IOException {
        Files.writeString(root.resolve("apps/deploy.jar"), "previous");

        assertEquals(root.resolve("apps/deploy.jar"), roots.resolveForWrite("apps", "apps/deploy.jar", 10));
    }

    @Test
    void aWriteIntoADirectoryThatDoesNotExistYetIsRefused() {
        FileRejectedException failure = assertThrows(
                FileRejectedException.class, () -> roots.resolveForWrite("apps", "apps/not-made-yet/a.txt", 10));
        assertTrue(failure.getMessage().contains("does not create directories"), failure.getMessage());
    }

    @Test
    void anExistingSymlinkAtTheTargetIsNotWrittenThrough() throws IOException {
        Path outside = Files.createDirectories(dir.resolve("outside2"));
        symlink(root.resolve("apps/fake.txt"), outside.resolve("real.txt"));

        assertThrows(FileRejectedException.class, () -> roots.resolveForWrite("apps", "apps/fake.txt", 10));
    }

    @Test
    void configurationIsCheckedTheSameWayAsPaths() {
        assertThrows(IllegalArgumentException.class, () -> FileRoots.parse("rel=relative/dir", LIMIT));
        assertThrows(IllegalArgumentException.class, () -> FileRoots.parse("a=" + root + ",a=" + root, LIMIT));
        assertThrows(IllegalArgumentException.class, () -> FileRoots.parse("no-separator", LIMIT));
        assertThrows(IllegalArgumentException.class, () -> FileRoots.parse("a," + root, 0));
    }

    @Test
    void severalRootsAreAddressedById() throws IOException {
        Path other = Files.createDirectories(dir.resolve("other"));
        Files.createDirectories(other.resolve("deep"));
        FileRoots many = FileRoots.parse("a=" + root + ",b=" + other, LIMIT);

        assertEquals(List.of("a", "b"), List.copyOf(many.rootIds()));
        assertEquals(other.resolve("deep/x.txt"), many.resolveForWrite("b", "deep/x.txt", 10));
        assertThrows(FileRejectedException.class, () -> many.resolveForWrite("b", "../escape.txt", 10));
    }

    @Test
    void theEmptyPathIsRejectedNotDefaultedToTheRoot() {
        assertThrows(FileRejectedException.class, () -> roots.resolveForWrite("apps", null, 10));
        assertThrows(FileRejectedException.class, () -> roots.resolveForRead("apps", ""));
    }
}
