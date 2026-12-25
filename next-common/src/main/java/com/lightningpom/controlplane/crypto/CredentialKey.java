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
package com.lightningpom.controlplane.crypto;

/**
 * The one 32-byte key this deployment seals stored credentials with, resolved once at startup.
 *
 * <p>It exists so the asset cipher and the registry cipher cannot resolve two different keys: standalone
 * generates the key file on first boot, and two beans each resolving it would race exactly once, on the
 * deployment that has no key yet. {@code toString} prints nothing because a log line is not a key ring.
 */
public record CredentialKey(byte[] bytes) {

    public CredentialKey {
        if (bytes == null || bytes.length != 32) {
            throw new IllegalArgumentException("the credential key must be 32 bytes");
        }
    }

    @Override
    public String toString() {
        return "CredentialKey[redacted]";
    }
}
