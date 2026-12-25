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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.asset.core.asset.AssetFileGateway;
import com.lightningpom.asset.core.asset.AssetFileGateway.Listing;
import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.asset.core.asset.AssetPath;
import com.lightningpom.asset.core.terminal.HostKeyUnpinnedException;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.UUID;

/**
 * Lists one directory on an SSH asset. Listing is a read of the host, never a write, and it is not audited:
 * the two operations a chain has to answer are "who read a file's bytes" and "who changed one", and a browse
 * that recorded every step would bury both.
 */
public final class ListAssetFilesUseCase {

    private final AssetStore assets;
    private final AssetSecretCipher cipher;
    private final AssetFileGateway files;

    public ListAssetFilesUseCase(AssetStore assets, AssetSecretCipher cipher, AssetFileGateway files) {
        this.assets = assets;
        this.cipher = cipher;
        this.files = files;
    }

    public Listing list(Principal caller, UUID assetId, String path) {
        RoleBasedAuthorizer.require(caller, Action.READ_FILES, caller.tenant());
        Asset asset = assets.find(caller.tenant(), assetId).orElseThrow(AssetNotFoundException::new);
        RoleBasedAuthorizer.requireRow(
                caller, Action.READ_FILES, ResourceType.ASSET, caller.tenant(), asset.id(), asset.createdBy());
        // Browsing is the cheapest file verb, which makes it the cheapest way to learn a host's fingerprint
        // is missing - but the rule is the same one the read and write sides enforce: the verifier accepts a
        // first contact, and a listing that also opened a connection would have offered the stored credential
        // to whoever answered. The listing itself carries no secret, yet the connection to get it does.
        if (asset.hostKeyFingerprint() == null) {
            throw new HostKeyUnpinnedException(
                    "this asset has no pinned host key yet; probe it once before browsing files");
        }
        return files.list(asset, cipher.open(asset.secret()), AssetPath.normalize(path));
    }
}
