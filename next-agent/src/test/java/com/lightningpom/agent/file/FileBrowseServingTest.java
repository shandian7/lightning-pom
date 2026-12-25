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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileEntry;
import com.lightningpom.protocol.FileManageRequest;
import com.lightningpom.protocol.FileManageResult;
import com.lightningpom.protocol.MsgType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileBrowseServingTest {

    @TempDir
    Path temp;

    @Test
    void rootsListAndTextStayInsideTheConfiguredRoot() throws Exception {
        Path root = temp.resolve("files");
        Files.createDirectories(root.resolve("sub"));
        Files.writeString(root.resolve("hello.txt"), "hello world");
        Files.write(root.resolve("binary.dat"), new byte[] {0, 1, 2});
        FileBrowseServing serving = new FileBrowseServing(FileRoots.parse("files=" + root, 4_096));
        List<FileManageResult> answers = new ArrayList<>();
        TransferSink sink = (type, body) -> {
            assertEquals(MsgType.FILE_MANAGE_RESULT, type);
            answers.add((FileManageResult) body);
        };

        serving.handle(FileManageRequest.roots("r1"), sink);
        FileManageResult roots = answers.getLast();
        assertTrue(roots.accepted());
        assertEquals("files", roots.entries().getFirst().name());

        serving.handle(FileManageRequest.list("r2", "files", "", 100), sink);
        FileManageResult listing = answers.getLast();
        assertTrue(listing.accepted());
        List<String> names = listing.entries().stream().map(FileEntry::name).toList();
        assertTrue(names.contains("hello.txt"));
        assertTrue(names.contains("sub"));
        assertEquals(
                "sub",
                listing.entries().stream()
                        .filter(FileEntry::directory)
                        .findFirst()
                        .orElseThrow()
                        .name());

        serving.handle(FileManageRequest.readText("r3", "files", "hello.txt", 0, 100), sink);
        FileManageResult text = answers.getLast();
        assertTrue(text.accepted());
        assertEquals("hello world", text.text());
        assertFalse(text.truncated());
        assertFalse(text.binary());

        serving.handle(FileManageRequest.readText("r4", "files", "binary.dat", 0, 100), sink);
        FileManageResult binary = answers.getLast();
        assertTrue(binary.accepted());
        assertTrue(binary.binary());
        assertNull(binary.text());
    }

    /**
     * A directory longer than the window has to say it was cut: the operator otherwise reads a short list
     * as the whole directory and acts on what is missing.
     */
    @Test
    void aDirectoryLongerThanTheWindowSaysItWasCut() throws Exception {
        Path root = temp.resolve("files");
        Files.createDirectories(root);
        for (int index = 0; index < 5; index++) {
            Files.writeString(root.resolve("file-" + index + ".txt"), "x");
        }
        FileBrowseServing serving = new FileBrowseServing(FileRoots.parse("files=" + root, 4_096));
        List<FileManageResult> answers = new ArrayList<>();
        TransferSink sink = (type, body) -> answers.add((FileManageResult) body);

        serving.handle(FileManageRequest.list("r1", "files", "", 5), sink);
        FileManageResult exact = answers.getLast();
        assertTrue(exact.accepted());
        assertEquals(5, exact.entries().size());
        assertFalse(exact.truncated(), "a directory that fits the window is not a cut one");

        serving.handle(FileManageRequest.list("r2", "files", "", 4), sink);
        FileManageResult cut = answers.getLast();
        assertTrue(cut.accepted());
        assertEquals(4, cut.entries().size());
        assertTrue(cut.truncated(), "a directory longer than the window has to say so");
    }

    @Test
    void aPathThatClimbsOutIsRefused() {
        FileBrowseServing serving = new FileBrowseServing(FileRoots.parse("files=" + temp, 4_096));
        List<FileManageResult> answers = new ArrayList<>();
        TransferSink sink = (type, body) -> answers.add((FileManageResult) body);

        serving.handle(FileManageRequest.list("r1", "files", "../", 100), sink);

        FileManageResult refused = answers.getLast();
        assertFalse(refused.accepted());
        assertEquals(ErrorCode.INVALID_REQUEST, refused.code());
    }
}
