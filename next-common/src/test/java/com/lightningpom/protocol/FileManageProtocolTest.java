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
