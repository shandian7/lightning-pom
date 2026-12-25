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
package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Receipt for everything received up to and including {@code throughIndex}.
 *
 * <p>One cumulative number rather than per-block acks, because the sender's window is what has to stay
 * inside the control plane's send buffer: an ack moves the window, and a lost ack only delays it — the
 * receiver is idempotent by block index, so a retransmit is never wrong.
 */
public record FileAck(String transferId, int throughIndex, long bytesReceived) implements TransferFrame {

    public FileAck {
        Objects.requireNonNull(transferId, "transferId");
        if (throughIndex < 0) {
            throw new IllegalArgumentException("throughIndex must not be negative");
        }
        if (bytesReceived < 0) {
            throw new IllegalArgumentException("bytesReceived must not be negative");
        }
    }
}
