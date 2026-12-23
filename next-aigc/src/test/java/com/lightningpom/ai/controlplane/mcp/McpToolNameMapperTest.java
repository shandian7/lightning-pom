package com.lightningpom.ai.controlplane.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class McpToolNameMapperTest {

    @Test
    void namesAreStableWithinARunAndIsolatedByServer() {
        McpToolNameMapper mapper = new McpToolNameMapper();
        String first = mapper.register(1, "server-a", "list assets");
        String second = mapper.register(2, "server-b", "list assets");
        assertNotEquals(first, second);
        assertEquals(first, mapper.internalName("server-a", "list assets"));
        assertEquals(new McpToolNameMapper.RemoteTool("server-a", "list assets"), mapper.resolve(first));
        assertTrue(first.length() <= 128);
        assertTrue(first.matches("[A-Za-z0-9_-]+"));
        assertThrows(IllegalArgumentException.class, () -> mapper.resolve("not_mapped"));
    }
}
