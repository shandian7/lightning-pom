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
package com.lightningpom.core.usecase;

import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.credential.CredentialRotationStore;
import com.lightningpom.core.credential.CredentialRotationStore.VersionCounts;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The read-only half of key rotation: which versions this deployment can open and how many rows still name
 * each one.
 *
 * <p>A version of the ring is listed even when no row names it any more, with a zero count: that zero is the
 * operator's signal that the old key may leave the ring. Rows naming a version the ring does not hold are
 * listed too, because those rows cannot be opened at all and have to be seen before the key is dropped.
 */
public final class ViewCredentialKeyringUseCase {

    private final CredentialKeyring keyring;
    private final CredentialRotationStore store;
    private final PlatformAdminStore admins;

    public ViewCredentialKeyringUseCase(
            CredentialKeyring keyring, CredentialRotationStore store, PlatformAdminStore admins) {
        this.keyring = keyring;
        this.store = store;
        this.admins = admins;
    }

    public record VersionView(
            int version,
            int asset,
            int dockerRegistry,
            int gitRepository,
            int buildHook,
            int alertChannel,
            int tenantVariable,
            int pipelineTrigger,
            int total) {}

    public record KeyringView(int activeVersion, List<VersionView> versions) {}

    public KeyringView view(Principal caller) {
        ListPlatformTenantsUseCase.requirePlatformAdmin(caller, admins);
        Map<Integer, VersionCounts> counts = store.countsByVersion();
        Set<Integer> versions = new TreeSet<>(keyring.versions());
        versions.addAll(counts.keySet());
        List<VersionView> rows = versions.stream()
                .map(version -> {
                    VersionCounts count = counts.getOrDefault(version, new VersionCounts(0, 0, 0, 0, 0, 0, 0));
                    return new VersionView(
                            version,
                            count.asset(),
                            count.dockerRegistry(),
                            count.gitRepository(),
                            count.buildHook(),
                            count.alertChannel(),
                            count.tenantVariable(),
                            count.pipelineTrigger(),
                            count.total());
                })
                .toList();
        return new KeyringView(keyring.activeVersion(), rows);
    }
}
