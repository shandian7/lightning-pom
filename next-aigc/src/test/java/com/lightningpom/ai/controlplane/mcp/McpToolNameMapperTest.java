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
