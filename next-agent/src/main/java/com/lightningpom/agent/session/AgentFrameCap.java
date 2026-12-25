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
package com.lightningpom.agent.session;

import java.util.ArrayList;
import java.util.List;

/**
 * The ceiling on one list frame, shared by every list the agent sends.
 *
 * <p>About 1,500 containers is enough to cross the session's 262,144-character frame limit, and the control
 * plane answers an unreadable frame by closing the session - which would take the machine's transfers and
 * commands with it. Truncating and saying so keeps the session, and the operator knows to narrow the view.
 *
 * <p>The estimate is each row's own text plus a small allowance per field; it does not need to be exact, only
 * conservative enough to leave the frame header room. The first row is always kept, so a single unusually long
 * row still gives an answer instead of an empty list.
 */
final class AgentFrameCap {

    private static final int MAX_ENTRIES = 500;

    /** 200 KiB of estimated body text, leaving the frame's header and JSON punctuation under 256 KiB. */
    private static final int MAX_CHARS = 200_000;

    private AgentFrameCap() {}

    /** One list and whether the machine stopped before it ran out of room. */
    record Capped<T>(List<T> items, boolean truncated) {}

    /** Keeps as many rows as the frame can carry, and says whether any were left out. */
    static <T> Capped<T> capped(List<T> all) {
        List<T> kept = new ArrayList<>();
        int chars = 0;
        for (T item : all) {
            int size = item.toString().length() + 64;
            if (!kept.isEmpty() && (kept.size() >= MAX_ENTRIES || chars + size > MAX_CHARS)) {
                return new Capped<>(List.copyOf(kept), true);
            }
            kept.add(item);
            chars += size;
        }
        return new Capped<>(List.copyOf(kept), false);
    }
}
