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
package com.lightningpom.ai.core.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.lightningpom.core.ai.AiCatalogConflictException;
import com.lightningpom.core.ai.AiCatalogException;
import org.junit.jupiter.api.Test;

/**
 * The two catalog refusals, and the two places they are mapped from.
 *
 * <p>Both carry a message only - the handler decides the status from the type. What a caller can get wrong is
 * the cause: {@link AiCatalogConflictException} accepts one, and dropping it would hide the constraint violation
 * behind a sentence about the row.
 */
class AiCatalogExceptionsTest {

    @Test
    void keepsTheMessageAndTheCauseItWasGiven() {
        RuntimeException cause = new RuntimeException("duplicate key");
        AiCatalogConflictException conflict = new AiCatalogConflictException("the provider key is taken", cause);
        assertEquals("the provider key is taken", conflict.getMessage());
        assertSame(cause, conflict.getCause());

        AiCatalogException missing = new AiCatalogException("no such model");
        assertEquals("no such model", missing.getMessage());
        assertEquals(null, missing.getCause());
    }
}
