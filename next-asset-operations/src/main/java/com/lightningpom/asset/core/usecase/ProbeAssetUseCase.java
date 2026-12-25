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
import com.lightningpom.asset.core.asset.ProbeOutcome;
import com.lightningpom.asset.core.asset.ProbeResult;
import com.lightningpom.asset.core.asset.SshProbe;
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
 * Connects to an asset and authenticates, without opening a shell, and pins the host key on first
 * contact.
 *
 * <p>The pin is written here rather than in the adapter because it is a fact about the asset, not
 * about the connection: the same call that proves the host is reachable is the one that decides what
 * this asset's identity is from now on. A later mismatch is refused by the adapter before any
 * credential is offered, and the only way to accept a new key is {@link ResetAssetHostKeyUseCase}.
 */
public final class ProbeAssetUseCase {

    public static final String PIN_ACTION = "asset.host_key.pin";

    private final AssetStore assets;
    private final AssetSecretCipher cipher;
    private final SshProbe probe;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ProbeAssetUseCase(
            AssetStore assets, AssetSecretCipher cipher, SshProbe probe, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.assets = assets;
        this.cipher = cipher;
        this.probe = probe;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public ProbeOutcome probe(Principal caller, UUID assetId, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_ASSETS, caller.tenant());
        Asset asset = assets.find(caller.tenant(), assetId).orElseThrow(AssetNotFoundException::new);
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_ASSETS, ResourceType.ASSET, caller.tenant(), asset.id(), asset.createdBy());
        AssetCredentials credentials = cipher.open(asset.secret());
        ProbeResult result = probe.probe(asset, credentials);
        if (asset.hostKeyFingerprint() == null) {
            Asset pinned = asset.pinHostKey(result.hostKeyFingerprint(), now, caller.id());
            unitOfWork.run(() -> {
                if (!assets.update(pinned, asset.updatedAt())) {
                    throw new AssetConcurrentUpdateException(
                            "asset " + assetId + " changed while the probe was running; probe again");
                }
                audit.append(AuditEvent.of(
                        caller.tenant(),
                        caller.id(),
                        PIN_ACTION,
                        AuditTargets.ASSET + assetId,
                        AuditDetails.of("fingerprint", result.hostKeyFingerprint()),
                        now));
            });
            return new ProbeOutcome(result.hostKeyFingerprint(), true);
        }
        return new ProbeOutcome(result.hostKeyFingerprint(), false);
    }
}
