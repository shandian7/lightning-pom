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
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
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
 * Edits the readable fields and, when a credential is supplied, rotates it. Omitting the credential
 * is the "keep it" instruction - an edit form that leaves the password blank must not erase it, and
 * must not have to carry the old value back to the server to preserve it.
 *
 * <p>The rotation event is separate from the update event because they answer different questions:
 * "who changed this host's port" and "who touched this host's credential" are both asked after an
 * incident, and a single event would only answer one.
 */
public final class UpdateAssetUseCase {

    public static final String UPDATE_ACTION = "asset.update";
    public static final String ROTATE_ACTION = "asset.credential.rotate";

    private final AssetStore assets;
    private final AssetSecretCipher cipher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public UpdateAssetUseCase(AssetStore assets, AssetSecretCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.assets = assets;
        this.cipher = cipher;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public Asset update(
            Principal caller,
            UUID assetId,
            String name,
            String host,
            int port,
            String username,
            AssetCredentials credentialsOrNull,
            String remark,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_ASSETS, caller.tenant());
        Asset current = assets.find(caller.tenant(), assetId).orElseThrow(AssetNotFoundException::new);
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_ASSETS, ResourceType.ASSET, caller.tenant(), current.id(), current.createdBy());
        Asset updated = current.withDetails(name, host, port, username, remark, now, caller.id());
        if (credentialsOrNull != null) {
            updated =
                    updated.withSecret(credentialsOrNull.authType(), cipher.seal(credentialsOrNull), now, caller.id());
        }
        Asset written = updated;
        unitOfWork.run(() -> {
            if (!assets.update(written, current.updatedAt())) {
                throw new AssetConcurrentUpdateException(
                        "asset " + assetId + " changed while this edit was being prepared; reload and try again");
            }
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    UPDATE_ACTION,
                    AuditTargets.ASSET + written.id(),
                    written.auditDetail(),
                    now));
            if (credentialsOrNull != null) {
                audit.append(AuditEvent.of(
                        caller.tenant(),
                        caller.id(),
                        ROTATE_ACTION,
                        AuditTargets.ASSET + written.id(),
                        AuditDetails.of("auth", written.authType()),
                        now));
            }
        });
        return written;
    }
}
