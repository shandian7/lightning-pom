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
package com.lightningpom.asset.controlplane.asset;

import com.lightningpom.controlplane.crypto.CredentialEnvelopes;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import java.util.Map;

/**
 * The asset half of the shared envelope: it delegates to the platform's common cipher so the asset
 * service and the key-rotation pass cannot drift apart on the format.
 */
public final class AesGcmAssetSecretCipher implements AssetSecretCipher {

    private final CredentialEnvelopes.AssetSecret delegate;

    public AesGcmAssetSecretCipher(byte[] key) {
        this(new CredentialKeyring(Map.of(1, key), 1));
    }

    public AesGcmAssetSecretCipher(CredentialKeyring keys) {
        this.delegate = new CredentialEnvelopes.AssetSecret(keys);
    }

    @Override
    public SealedSecret seal(AssetCredentials credentials) {
        return delegate.seal(credentials);
    }

    @Override
    public AssetCredentials open(SealedSecret sealed) {
        return delegate.open(sealed);
    }
}
