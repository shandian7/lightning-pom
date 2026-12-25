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
package com.lightningpom.platform.controlplane.logging;

/**
 * Short, printable labels for anything that reached us from the wire and is going into a log line or
 * an audit detail.
 *
 * <p>Lives in the adapters bundle rather than beside the security classes that also call it: the agent
 * session adapter needs it too, and the lower layer is the only side both callers can depend on
 * without turning this module's edge (control plane -> adapters) into a cycle.
 *
 * <p>A login name is attacker-chosen text. Carriage return and line feed in it would let one attempt
 * pose as several log entries, which is precisely how an audit trail stops being evidence. Control
 * characters are dropped rather than escaped, and the length is capped, because the label is a
 * description of the attempt and not the attempt itself.
 */
public final class LogLabels {

    private static final int MAX_CHARS = 64;

    private LogLabels() {}

    public static String safe(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "<empty>";
        }

        StringBuilder out = new StringBuilder(Math.min(raw.length(), MAX_CHARS));
        for (int i = 0; i < raw.length() && out.length() < MAX_CHARS; i++) {
            char c = raw.charAt(i);
            if (c >= 0x20 && c < 0x7f) {
                out.append(c);
            }
        }
        return out.isEmpty() ? "<unspeakable>" : out.toString();
    }
}
