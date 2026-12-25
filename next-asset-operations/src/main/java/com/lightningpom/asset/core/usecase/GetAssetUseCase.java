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

import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.UUID;

/** Reads one asset's metadata, scoped to the caller's tenant. */
public final class GetAssetUseCase {

    private final AssetStore assets;

    public GetAssetUseCase(AssetStore assets) {
        this.assets = assets;
    }

    public Asset get(Principal caller, UUID assetId) {
        RoleBasedAuthorizer.require(caller, Action.READ_ASSETS, caller.tenant());
        Asset asset = assets.find(caller.tenant(), assetId).orElseThrow(AssetNotFoundException::new);
        RoleBasedAuthorizer.requireRow(
                caller, Action.READ_ASSETS, ResourceType.ASSET, caller.tenant(), asset.id(), asset.createdBy());
        return asset;
    }
}
