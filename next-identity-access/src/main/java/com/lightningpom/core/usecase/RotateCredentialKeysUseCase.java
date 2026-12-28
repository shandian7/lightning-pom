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

import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.credential.CredentialRotationStore;
import com.lightningpom.core.credential.CredentialRotationStore.SecretRow;
import com.lightningpom.core.credential.CredentialRotationStore.VersionCounts;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.mcp.McpServerSecretCipher;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.observation.AuditGapSupport;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.variable.TenantVariableCipher;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Re-seals every stored credential to the keyring's active key version, in one transaction.
 *
 * <p>The set is every table the keyring opens, the tenant's sealed variables included: a rotation that skipped
 * them would leave values behind that the old key alone can read, which is the one outcome rotation exists to
 * prevent.
 *
 * <p>The operator decides when a new key becomes active by putting it in the deployment's keyring; this use
 * case moves the rows to it. The invariant is one version at a time: the active version must be exactly one
 * above the newest version still referenced, so a rotation can never skip a version and leave rows that no
 * key in the ring can open. The audit row names the version and the counts, never a secret.
 */
public final class RotateCredentialKeysUseCase {

    public static final String VERB = "credential.rotate";

    private static final System.Logger LOG = System.getLogger(RotateCredentialKeysUseCase.class.getName());

    private final CredentialRotationStore store;
    private final CredentialKeyring keyring;
    private final PlatformAdminStore admins;
    private final AssetSecretCipher assets;
    private final DockerRegistryCipher registries;
    private final GitRepositoryCipher repositories;
    private final BuildHookCipher hooks;
    private final AlertChannelCipher alertChannels;
    private final TenantVariableCipher tenantVariables;
    private final McpServerSecretCipher mcpServers;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter auditGaps;

    public RotateCredentialKeysUseCase(
            CredentialRotationStore store,
            CredentialKeyring keyring,
            PlatformAdminStore admins,
            AssetSecretCipher assets,
            DockerRegistryCipher registries,
            GitRepositoryCipher repositories,
            BuildHookCipher hooks,
            AlertChannelCipher alertChannels,
            TenantVariableCipher tenantVariables,
            McpServerSecretCipher mcpServers,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        this.store = store;
        this.keyring = keyring;
        this.admins = admins;
        this.assets = assets;
        this.registries = registries;
        this.repositories = repositories;
        this.hooks = hooks;
        this.alertChannels = alertChannels;
        this.tenantVariables = tenantVariables;
        this.mcpServers = mcpServers;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.auditGaps = auditGaps;
    }

    public record Rotation(int activeVersion, int reSealed, Map<Integer, VersionCounts> versions) {}

    public Rotation rotate(Principal caller, boolean confirm, int expectedVersion, Instant now) {
        ListPlatformTenantsUseCase.requirePlatformAdmin(caller, admins);
        if (!confirm) {
            throw new IllegalArgumentException("confirm must be true");
        }

        int target = keyring.activeVersion();
        try {
            return unitOfWork.run(() -> {
                // The guard row first: everything this transaction reads then answers against a state no other
                // rotation can move underneath it, because that rotation is blocked on the same row until this
                // commit. Without it the two checks below are a check-then-act pair - two concurrent calls read
                // the same newest, both pass, and both re-seal every row.
                store.lock();
                Map<Integer, VersionCounts> before = store.countsByVersion();
                int newest = before.keySet().stream()
                        .mapToInt(Integer::intValue)
                        .max()
                        .orElse(0);
                if (expectedVersion != newest) {
                    throw new IllegalArgumentException(
                            "expectedVersion is " + expectedVersion + " but the newest stored version is " + newest);
                }
                if (newest > 0 && target != newest + 1) {
                    throw new IllegalArgumentException(
                            "the active key version must be exactly one above the newest stored version " + newest
                                    + ", got " + target);
                }
                List<SecretRow> rows = store.secretRows();
                int reSealed = 0;
                for (SecretRow row : rows) {
                    if (row.keyVersion() == target) {
                        continue;
                    }
                    SealedSecret fresh = reSeal(row, new SealedSecret(row.ciphertext(), row.keyVersion()));
                    store.replace(row.table(), row.tenant(), row.handle(), fresh.ciphertext(), fresh.keyVersion());
                    reSealed++;
                }
                audit.append(AuditEvent.of(
                        caller.tenant(),
                        caller.id(),
                        VERB,
                        AuditTargets.PLATFORM,
                        AuditDetails.of("from", newest, "to", target, "count", rows.size(), "result", reSealed),
                        now));
                return new Rotation(target, reSealed, store.countsByVersion());
            });
        } catch (RuntimeException rolledBack) {
            // The rotation rolled back, so nothing was re-sealed. The gap is still recorded: the operator
            // asked for a rotation and the chain cannot show that it did not happen.
            AuditGapSupport.record(auditGaps, LOG, "action=" + VERB, rolledBack);
            return Failures.rethrow(rolledBack);
        }
    }

    private SealedSecret reSeal(SecretRow row, SealedSecret old) {
        return switch (row.table()) {
            case CredentialRotationStore.ASSET -> assets.seal(assets.open(old));
            case CredentialRotationStore.DOCKER_REGISTRY -> registries.seal(registries.open(old));
            case CredentialRotationStore.GIT_REPOSITORY, CredentialRotationStore.GIT_REPOSITORY_SVN ->
                repositories.seal(repositories.open(old));
            case CredentialRotationStore.BUILD_HOOK -> hooks.seal(hooks.open(old));
            case CredentialRotationStore.ALERT_CHANNEL -> alertChannels.seal(alertChannels.open(old));
            case CredentialRotationStore.TENANT_VARIABLE -> tenantVariables.seal(tenantVariables.open(old));
            case CredentialRotationStore.PIPELINE_TRIGGER -> hooks.seal(hooks.open(old));
            case CredentialRotationStore.MCP_SERVER ->
                mcpServers.seal(row.tenant(), row.handle(), mcpServers.open(row.tenant(), row.handle(), old));
            default -> throw new IllegalArgumentException("unknown credential table " + row.table());
        };
    }
}
