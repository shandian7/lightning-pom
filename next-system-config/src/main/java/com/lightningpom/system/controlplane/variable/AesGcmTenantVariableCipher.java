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
package com.lightningpom.system.controlplane.variable;

import com.lightningpom.controlplane.crypto.AesGcmBox;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.variable.TenantVariableCipher;

/**
 * A tenant variable's value in the platform's shared envelope. One value is one seal, unlike the service
 * environment's map envelope: the variable table stores one row per name, so there is no second encoding rule to
 * invent here - {@link AesGcmBox} already carries the nonce, tag and key version.
 */
public final class AesGcmTenantVariableCipher implements TenantVariableCipher {

    private final AesGcmBox box;

    public AesGcmTenantVariableCipher(CredentialKeyring keys) {
        this.box = new AesGcmBox(keys, "tenant variable");
    }

    @Override
    public SealedSecret seal(String plaintext) {
        return box.seal(plaintext);
    }

    @Override
    public String open(SealedSecret sealed) {
        return box.open(sealed);
    }
}
