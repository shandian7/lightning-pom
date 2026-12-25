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

import com.lightningpom.protocol.FileWriteRequest;
import com.lightningpom.protocol.FileWriteResult;
import com.lightningpom.protocol.MsgType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileWriteServingTest {

    @TempDir
    Path temp;

    @Test
    void writeMkdirRenameDeleteAndChmodStayInsideTheRoot() throws Exception {
        Path root = temp.resolve("files");
        Files.createDirectories(root);
        FileWriteServing serving =
                new FileWriteServing(FileRoots.parse("files=" + root, 4_096), temp.resolve("backups"));
        List<FileWriteResult> answers = new ArrayList<>();
        TransferSink sink = (type, body) -> {
            assertEquals(MsgType.FILE_WRITE_RESULT, type);
            answers.add((FileWriteResult) body);
        };

        serving.handle(FileWriteRequest.writeText("w1", "files", "a.txt", "one"), sink);
        assertTrue(answers.getLast().accepted());
        assertEquals("one", Files.readString(root.resolve("a.txt")));

        serving.handle(FileWriteRequest.writeText("w2", "files", "a.txt", "two"), sink);
        assertTrue(answers.getLast().accepted());
        assertEquals("two", Files.readString(root.resolve("a.txt")));
        assertTrue(answers.getLast().backupPath() != null);

        serving.handle(FileWriteRequest.mkdir("w3", "files", "dir"), sink);
        assertTrue(Files.isDirectory(root.resolve("dir")));

        serving.handle(FileWriteRequest.rename("w4", "files", "a.txt", "dir/b.txt"), sink);
        assertTrue(Files.exists(root.resolve("dir/b.txt")));
        assertFalse(Files.exists(root.resolve("a.txt")));

        serving.handle(FileWriteRequest.chmod("w5", "files", "dir/b.txt", "600"), sink);
        if (Files.getFileAttributeView(root.resolve("dir/b.txt"), PosixFileAttributeView.class) != null) {
            assertTrue(answers.getLast().accepted(), "a filesystem with POSIX modes applies the mode");
        } else {
            // Windows has no POSIX mode bits; the write face can only refuse the request there.
            assertFalse(answers.getLast().accepted(), "a filesystem without POSIX modes cannot apply a chmod");
        }

        serving.handle(FileWriteRequest.delete("w6", "files", "dir/b.txt"), sink);
        assertFalse(Files.exists(root.resolve("dir/b.txt")));

        serving.handle(FileWriteRequest.writeText("w7", "files", "../escape.txt", "x"), sink);
        assertFalse(answers.getLast().accepted());
    }
}
