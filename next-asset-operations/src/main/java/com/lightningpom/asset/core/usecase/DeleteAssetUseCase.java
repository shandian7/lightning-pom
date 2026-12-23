package com.lightningpom.asset.core.usecase;

import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.UUID;

/**
 * Removes an asset. The row and its audit event share one transaction; an asset that disappears
 * without a chain entry would be the case where nobody can answer where it went.
 */
public final class DeleteAssetUseCase {

    public static final String ACTION = "asset.delete";

    private final AssetStore assets;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public DeleteAssetUseCase(AssetStore assets, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.assets = assets;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public void delete(Principal caller, UUID assetId, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_ASSETS, caller.tenant());
        Asset asset = assets.find(caller.tenant(), assetId).orElseThrow(AssetNotFoundException::new);
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_ASSETS, ResourceType.ASSET, caller.tenant(), asset.id(), asset.createdBy());
        unitOfWork.run(() -> {
            assets.delete(caller.tenant(), assetId);
            audit.append(AuditEvent.of(
                    caller.tenant(), caller.id(), ACTION, AuditTargets.ASSET + assetId, asset.auditDetail(), now));
        });
    }
}
