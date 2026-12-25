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
 * The sender says it has sent everything, and hands over what the receiver must independently agree to.
 *
 * <p>{@code totalBytes} and {@code sha256} repeat the {@link FileOpen} declaration: a transfer that arrived
 * short or with a hole would otherwise publish a file that matches a digest nobody checked it against.
 */
public record FileClose(String transferId, long totalBytes, OpaqueBytes sha256) implements TransferFrame {

    public FileClose {
        Objects.requireNonNull(transferId, "transferId");
        Objects.requireNonNull(sha256, "sha256");
        if (totalBytes <= 0) {
            throw new IllegalArgumentException("totalBytes must be positive");
        }
        if (sha256.length() != 32) {
            throw new IllegalArgumentException("the file digest must be a SHA-256, got " + sha256.length() + " bytes");
        }
    }
}
