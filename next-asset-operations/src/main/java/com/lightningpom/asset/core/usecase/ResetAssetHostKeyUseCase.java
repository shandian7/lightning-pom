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

import com.lightningpom.asset.core.asset.AssetConcurrentUpdateException;
import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.asset.core.asset.AssetSessionInvalidator;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditDetails;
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
 * Forgets the pinned host key so the next probe may pin a new one.
 *
 * <p>This is a deliberate, audited act: the operator is expected to have compared the new fingerprint
 * out of band. The old value stays in the audit detail, so "who accepted the new key and when" has an
 * answer that does not depend on anyone remembering.
 */
public final class ResetAssetHostKeyUseCase {

    public static final String ACTION = "asset.host_key.reset";

    private final AssetStore assets;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AssetSessionInvalidator sessions;

    public ResetAssetHostKeyUseCase(
            AssetStore assets, AuditRecorder audit, UnitOfWork unitOfWork, AssetSessionInvalidator sessions) {
        this.assets = assets;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.sessions = sessions;
    }

    /** @return whether a pin existed and was cleared */
    public boolean reset(Principal caller, UUID assetId, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_ASSETS, caller.tenant());
        Asset asset = assets.find(caller.tenant(), assetId).orElseThrow(AssetNotFoundException::new);
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_ASSETS, ResourceType.ASSET, caller.tenant(), asset.id(), asset.createdBy());
        if (asset.hostKeyFingerprint() == null) {
            return false;
        }
        Asset cleared = asset.clearHostKey(now, caller.id());
        unitOfWork.run(() -> {
            if (!assets.update(cleared, asset.updatedAt())) {
                throw new AssetConcurrentUpdateException(
                        "asset " + assetId + " changed while the reset was being prepared; reload and try again");
            }
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.ASSET + assetId,
                    AuditDetails.of("fingerprint", asset.hostKeyFingerprint()),
                    now));
        });
        // The pin is gone, so every idle SFTP connection this asset opened is stale by definition: evict them
        // after the write lands, never before, so a failed reset does not close healthy sessions.
        sessions.evict(assetId);
        return true;
    }
}
