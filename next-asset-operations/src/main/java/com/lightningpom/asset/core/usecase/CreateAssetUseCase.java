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

import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.UUID;

/**
 * Records an SSH host for the caller's tenant and seals the credential in the same transaction as the
 * audit event.
 *
 * <p>The credential enters this method and leaves it sealed: the returned {@link Asset} carries a
 * ciphertext, so a controller that forgets to map to a view still cannot echo the secret. That is the
 * one property the old product's asset API did not have at all - it stored and exported the password.
 */
public final class CreateAssetUseCase {

    public static final String ACTION = "asset.create";

    private final AssetStore assets;
    private final AssetSecretCipher cipher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public CreateAssetUseCase(AssetStore assets, AssetSecretCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.assets = assets;
        this.cipher = cipher;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public Asset create(
            Principal caller,
            String name,
            String host,
            int port,
            String username,
            AssetCredentials credentials,
            String remark,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_ASSETS, caller.tenant());
        Asset asset = new Asset(
                UUID.randomUUID(),
                caller.tenant(),
                name,
                host,
                port,
                username,
                credentials.authType(),
                cipher.seal(credentials),
                null,
                remark,
                now,
                caller.id(),
                now,
                caller.id());
        unitOfWork.run(() -> {
            assets.create(asset);
            audit.append(AuditEvent.of(
                    caller.tenant(), caller.id(), ACTION, AuditTargets.ASSET + asset.id(), asset.auditDetail(), now));
        });
        return asset;
    }
}
