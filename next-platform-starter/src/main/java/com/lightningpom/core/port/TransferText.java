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

/**
 * The text a file transfer is described by, checked once for both directions.
 *
 * <p>Blank is refused because a transfer that cannot say which root or which path gives the agent nothing to
 * act on. Control characters are refused for two plainer reasons than safety: the agent's own admission point
 * ({@code FileRoots}) rejects them, so sending them costs a whole handshake to be told no, and a string that
 * survives the round trip ends up inside the audit detail, which is read as {@code key=value} pairs by
 * whoever follows the trail later.
 *
 * <p>This is not a second copy of the agent's rule. The agent decides what may touch its disk and keeps that
 * decision for itself; this is the control plane refusing its own callers before bothering a customer machine
 * with it.
 */
final class TransferText {

    private TransferText() {}

    static void require(String field, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                throw new IllegalArgumentException(field + " may not contain control characters");
            }
        }
    }
}
