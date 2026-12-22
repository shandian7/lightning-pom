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
