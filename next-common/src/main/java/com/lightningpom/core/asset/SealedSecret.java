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
package com.lightningpom.core.asset;

/**
 * A credential after encryption: the bytes that go to the store, plus the key version that can open
 * them. {@code toString} is redacted because this record travels inside {@link Asset}, and a record's
 * generated toString would otherwise put the ciphertext into any log line that printed the asset.
 */
public record SealedSecret(String ciphertext, int keyVersion) {

    public SealedSecret {
        if (ciphertext == null || ciphertext.isBlank()) {
            throw new IllegalArgumentException("a sealed secret needs ciphertext");
        }
        if (keyVersion < 1) {
            throw new IllegalArgumentException("a sealed secret needs a key version of at least 1");
        }
    }

    @Override
    public String toString() {
        return "SealedSecret[redacted, keyVersion=" + keyVersion + "]";
    }
}
