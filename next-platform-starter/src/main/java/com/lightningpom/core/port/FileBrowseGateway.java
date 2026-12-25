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
package com.lightningpom.core.port;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.protocol.FileEntry;
import java.util.List;

/**
 * Read-only browsing of a managed machine's exposed file roots.
 *
 * <p>The port is deliberately separate from {@link FilePullGateway}: a pull moves a whole file through the
 * verified spool, while a browse returns a snapshot of names or a bounded text preview. Sharing one port
 * would make every caller decide which of the two it is holding from the arguments alone.
 */
public interface FileBrowseGateway {

    /** The root ids this agent configured, in the order the agent answers them. */
    List<FileEntry> roots(AgentRecord agent);

    /** One directory's entries; {@code path} may be empty for the root itself. */
    Listing list(AgentRecord agent, String rootId, String path, int limit);

    /** A bounded UTF-8 preview; the agent marks non-text files instead of guessing an encoding. */
    Text readText(AgentRecord agent, String rootId, String path, long offset, int limit);

    /**
     * One directory's entries and whether the directory held more names than the window allowed.
     *
     * <p>The flag is not decoration: an agent that stops at the window has to say so, or the listing reads as
     * the whole directory and the operator acts on a picture that is missing whatever was left out.
     */
    record Listing(List<FileEntry> entries, boolean truncated) {

        public Listing {
            entries = entries == null ? List.of() : List.copyOf(entries);
        }
    }

    record Text(String text, long sizeBytes, boolean truncated, boolean binary) {

        public Text {
            if (sizeBytes < 0) {
                throw new IllegalArgumentException("sizeBytes cannot be negative");
            }
            if (binary && text != null) {
                throw new IllegalArgumentException("a binary preview carries no text");
            }
            if (!binary && text == null) {
                throw new IllegalArgumentException("a text preview carries text");
            }
        }
    }
}
