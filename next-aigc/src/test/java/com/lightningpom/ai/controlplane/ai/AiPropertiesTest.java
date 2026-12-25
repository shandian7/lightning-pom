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
package com.lightningpom.ai.controlplane.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AiPropertiesTest {

    @Test
    void savedEndpointsOnlyNeedToParseAsAbsoluteUris() {
        AiProperties properties = new AiProperties(30);

        assertTrue(properties.isValidBaseUrl("https://models.example.com/v1"));
        assertTrue(properties.isValidBaseUrl("http://internal.example.com/v1"));
        assertTrue(properties.isValidBaseUrl("http://localhost:11434/v1"));
        assertFalse(properties.isValidBaseUrl("not a uri"));
        assertFalse(properties.isValidBaseUrl(""));
        assertFalse(properties.isValidBaseUrl(null));
    }

    @Test
    void theCallTimeoutKeepsASaneDefault() {
        assertEquals(30, new AiProperties(0).timeoutSeconds());
        assertEquals(45, new AiProperties(45).timeoutSeconds());
    }
}
