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
package com.lightningpom.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class FileManageProtocolTest {

    @Test
    void rootsRequestCarriesNoPathOrLimit() {
        FileManageRequest roots = FileManageRequest.roots("r1");
        assertEquals(FileManageAction.ROOTS, roots.action());
        assertEquals(null, roots.rootId());
        assertEquals(null, roots.relativePath());
        assertEquals(0, roots.offset());
        assertEquals(0, roots.limit());
    }

    @Test
    void listAndReadTextRequireARootAndBoundTheLimit() {
        assertEquals("root", FileManageRequest.list("r1", "root", "", 200).rootId());
        assertEquals("", FileManageRequest.list("r1", "root", null, 200).relativePath());
        assertThrows(IllegalArgumentException.class, () -> FileManageRequest.list("r1", "", "", 200));
        assertThrows(IllegalArgumentException.class, () -> FileManageRequest.list("r1", "root", "", 0));
        assertThrows(IllegalArgumentException.class, () -> FileManageRequest.readText("r1", "root", "", 0, 10));
        assertThrows(IllegalArgumentException.class, () -> FileManageRequest.readText("r1", "root", "a", -1, 10));
    }

    @Test
    void anAcceptedResultCarriesNoCodeAndARefusalNeedsOne() {
        FileEntry file = new FileEntry("a.txt", "root/a.txt", false, 12, 3);
        FileManageResult accepted = FileManageResult.accepted("r1", List.of(file), "hello", 12, false, false);
        assertTrue(accepted.accepted());
        assertEquals("hello", accepted.text());
        assertThrows(
                IllegalArgumentException.class,
                () -> new FileManageResult("r1", true, ErrorCode.INTERNAL, null, List.of(), null, 0, false, false));
        FileManageResult refused = FileManageResult.refused("r1", ErrorCode.NO_SUCH_FILE, "gone");
        assertFalse(refused.accepted());
        assertEquals(ErrorCode.NO_SUCH_FILE, refused.code());
        assertThrows(IllegalArgumentException.class, () -> FileManageResult.refused("r1", null, "gone"));
    }

    @Test
    void aRootEntryIsItsOwnNameAndPath() {
        FileEntry root = FileEntry.root("files");
        assertEquals("files", root.name());
        assertEquals("files", root.path());
        assertTrue(root.directory());
        assertEquals(0, root.sizeBytes());
    }
}
