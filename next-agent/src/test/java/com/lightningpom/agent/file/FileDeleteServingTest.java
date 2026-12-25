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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileDeleteRequest;
import com.lightningpom.protocol.FileDeleteResult;
import com.lightningpom.protocol.MsgType;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The agent's delete door: one file inside one configured root, and one answer for every request.
 *
 * <p>The reason this needs its own tests rather than riding on the push/pull ones is the answer's code:
 * "there was nothing there" (`NO_SUCH_FILE`) is what a release rollback reads to decide a file was created
 * by the release, while every other refusal means old content exists but could not be inspected. A single
 * `INVALID_REQUEST` for both would make the rollback record the wrong fact.
 */
class FileDeleteServingTest {

    @TempDir
    Path dir;

    private Path root;
    private FileDeleteServing serving;
    private final CopyOnWriteArrayList<Object> replies = new CopyOnWriteArrayList<>();

    @BeforeEach
    void exposeOneRoot() throws IOException {
        root = Files.createDirectories(dir.resolve("root"));
        serving = new FileDeleteServing(FileRoots.parse("apps=" + root, 1L << 20));
        replies.clear();
    }

    @Test
    void aRegularFileIsRemovedAndTheAnswerSaysSo() throws IOException {
        Files.writeString(root.resolve("widget.jar"), "old bytes", StandardCharsets.UTF_8);

        serve("apps", "widget.jar");

        assertFalse(Files.exists(root.resolve("widget.jar")));
        FileDeleteResult result = onlyReply();
        assertEquals(ErrorCode.OK, result.code());
        assertEquals("", result.detail(), "success carries no reason");
    }

    @Test
    void aFileThatIsNotThereIsItsOwnCodeSoACallerCanTellItFromARefusal() {
        serve("apps", "missing.jar");

        FileDeleteResult result = onlyReply();
        assertEquals(ErrorCode.NO_SUCH_FILE, result.code());
        assertTrue(result.detail().contains("no such file"), result.detail());
    }

    @Test
    void aDirectoryIsRefusedBecauseARollbackRemovesFilesNotTrees() throws IOException {
        Files.createDirectories(root.resolve("tree"));

        serve("apps", "tree");

        assertTrue(Files.isDirectory(root.resolve("tree")), "the directory is still there");
        assertEquals(ErrorCode.INVALID_REQUEST, onlyReply().code());
    }

    @Test
    void aLinkAtTheTargetIsRefusedRatherThanFollowed() throws IOException {
        Path outside = Files.writeString(dir.resolve("outside.txt"), "keep me", StandardCharsets.UTF_8);
        try {
            Files.createSymbolicLink(root.resolve("link.txt"), outside);
        } catch (UnsupportedOperationException | IOException noLinks) {
            Assumptions.assumeTrue(false, "this filesystem cannot create symbolic links: " + noLinks);
        }

        serve("apps", "link.txt");

        assertEquals(ErrorCode.INVALID_REQUEST, onlyReply().code());
        assertTrue(Files.exists(outside), "deleting through the link would have removed content outside the root");
        assertTrue(Files.isSymbolicLink(root.resolve("link.txt")));
    }

    @Test
    void anUnknownRootAndAnEscapingPathAreRefused() {
        serve("elsewhere", "widget.jar");
        assertEquals(ErrorCode.INVALID_REQUEST, onlyReply().code());

        replies.clear();
        serve("apps", "../outside.txt");
        assertEquals(ErrorCode.INVALID_REQUEST, onlyReply().code());
    }

    @Test
    void anAgentWithNoRootsSaysDeletionIsOff() {
        FileDeleteServing none = new FileDeleteServing(FileRoots.disabled());

        none.handle(
                MsgType.FILE_DELETE_REQUEST,
                new FileDeleteRequest("t-1", "apps", "widget.jar"),
                (type, body) -> replies.add(body));

        assertEquals(ErrorCode.NOT_SUPPORTED, onlyReply().code());
    }

    private void serve(String rootId, String relativePath) {
        serving.handle(
                MsgType.FILE_DELETE_REQUEST,
                new FileDeleteRequest("t-1", rootId, relativePath),
                (type, body) -> replies.add(body));
    }

    private FileDeleteResult onlyReply() {
        assertEquals(1, replies.size(), "one request receives exactly one answer");
        assertTrue(replies.getFirst() instanceof FileDeleteResult, replies.toString());
        return (FileDeleteResult) replies.getFirst();
    }
}
