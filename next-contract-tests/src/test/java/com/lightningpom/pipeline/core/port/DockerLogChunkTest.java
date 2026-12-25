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
package com.lightningpom.pipeline.core.port;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.port.DockerDaemon;
import org.junit.jupiter.api.Test;

/**
 * The port's log chunk is a value object, and its only refusal is the one every consumer would otherwise have
 * to repeat: an empty frame is not a line of logs, and a null is not text.
 */
class DockerLogChunkTest {

    @Test
    void aChunkCarriesNonEmptyText() {
        assertEquals("hello\n", new DockerDaemon.LogChunk("hello\n").text());

        assertThrows(NullPointerException.class, () -> new DockerDaemon.LogChunk(null));
        assertThrows(IllegalArgumentException.class, () -> new DockerDaemon.LogChunk(""));
    }
}
