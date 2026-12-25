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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class McpSensitiveDataTest {

    @Test
    void masksSensitiveKeysRecursivelyAndKeepsOtherArguments() {
        String masked = McpSensitiveData.maskJson(
                "{\"q\":\"ops\",\"nested\":{\"Authorization\":\"Bearer abc\",\"limit\":2}}", 10_000);
        assertTrue(masked.contains("ops"));
        assertTrue(masked.contains("***"));
        assertFalse(masked.contains("Bearer abc"));
    }

    @Test
    void invalidJsonNeverEchoesRawModelText() {
        String masked = McpSensitiveData.maskJson("token=very-secret", 10_000);
        assertFalse(masked.contains("very-secret"));
    }

    @Test
    void masksBearerAndCredentialLikeOutput() {
        String masked = McpSensitiveData.maskExcerpt("Authorization: Bearer abc.def token=xyz", 2_000);
        assertFalse(masked.contains("abc.def"));
        assertFalse(masked.contains("xyz"));
    }
}
