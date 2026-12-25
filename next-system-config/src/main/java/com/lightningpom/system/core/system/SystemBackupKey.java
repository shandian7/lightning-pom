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
package com.lightningpom.system.core.system;

import java.util.Base64;

/** The independent 32-byte key that opens backup archives; blank means the feature is not configured. */
public record SystemBackupKey(byte[] bytes) {

    public SystemBackupKey {
        if (bytes == null || bytes.length != 32) {
            throw new IllegalArgumentException("the backup key must be 32 bytes");
        }
        bytes = bytes.clone();
    }

    public static SystemBackupKey fromBase64(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return new SystemBackupKey(Base64.getDecoder().decode(text.trim()));
    }
}
