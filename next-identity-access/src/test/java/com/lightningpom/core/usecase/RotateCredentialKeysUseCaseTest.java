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

import static com.lightningpom.core.alert.AlertChannelConfig.Webhook;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.usecase.RecordingAudit;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.GitCredentials;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.credential.CredentialRotationStore;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.core.variable.TenantVariableCipher;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The rotation use case: one version forward, every row re-sealed, and the counts after the write.
 *
 * <p>The ciphers are fakes here; the point is which cipher each table uses and that the whole set moves in
 * one unit of work. The real AES envelope is covered by {@code AesGcmBoxTest}.
 */
class RotateCredentialKeysUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-16T12:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    private static final String ADMIN_ID = "00000000-0000-0000-0000-00000000a001";

    private final Runs store = new Runs();
    private final RecordingAudit audit = new RecordingAudit();
    private final Admins admins = new Admins().add(UUID.fromString(ADMIN_ID));

    @Test
    void rotateReSealsEveryRowToOneVersionAboveTheNewest() {
        store.add("asset", "a1", "asset-old");
        store.add("docker_registry", "r1", "registry-old");
        store.add("git_repository", "g1", "repository-old");
        store.add("build_hook", "h1", "hook-old");
        UseCase useCase = useCase();

        var rotation = useCase.rotate(platform(), true, 1, NOW);

        assertEquals(2, rotation.activeVersion());
        assertEquals(4, rotation.reSealed());
        assertEquals(4, rotation.versions().get(2).total());
        assertEquals("asset-new", store.rows.get("asset").ciphertext());
        assertEquals("registry-new", store.rows.get("docker_registry").ciphertext());
        assertEquals("repository-new", store.rows.get("git_repository").ciphertext());
        assertEquals("hook-new", store.rows.get("build_hook").ciphertext());
        assertTrue(store.rows.values().stream().allMatch(row -> row.keyVersion() == 2));
        assertEquals("credential.rotate", audit.byAction("credential.rotate").action());
    }

    @Test
    void anSvnRepositoryCredentialRotatesWithTheGitRows() {
        store.add("git_repository", "g1", "repository-old");
        store.add("git_repository_svn", "s1", "svn-old");
        UseCase useCase = useCase();

        var rotation = useCase.rotate(platform(), true, 1, NOW);

        assertEquals(2, rotation.reSealed(), "the SVN envelope has to move with the GIT one");
        assertEquals("repository-new", store.rows.get("git_repository_svn").ciphertext());
        assertEquals(2, store.rows.get("git_repository_svn").keyVersion());
        assertEquals(2, rotation.versions().get(2).gitRepository());
    }

    @Test
    void aSealedTenantVariableMovesWithTheCredentials() {
        store.add("asset", "a1", "asset-old");
        store.add("tenant_variable", "DB_PASSWORD", "variable-old");
        UseCase useCase = useCase();

        var rotation = useCase.rotate(platform(), true, 1, NOW);

        assertEquals(2, rotation.reSealed(), "the variable is one more row in the same transaction");
        assertEquals(
                "variable-new",
                store.rows.get("tenant_variable").ciphertext(),
                "the variable's envelope is opened by the same keyring, so it has to move with the rest");
        assertEquals(2, store.rows.get("tenant_variable").keyVersion());
        assertEquals(
                1,
                rotation.versions().get(2).tenantVariable(),
                "the read surface reports the variable rows separately, so an operator can see what is left");
    }

    @Test
    void theGuardRowIsLockedBeforeAnythingIsRead() {
        store.add("asset", "a1", "asset-old");
        UseCase useCase = useCase();

        useCase.rotate(platform(), true, 1, NOW);

        // The lock is the transaction's first statement: a rotation that read the counts before taking it
        // could pass the expected-version check against a state another rotation is already moving.
        assertEquals(List.of("lock", "counts", "rows"), store.calls.subList(0, 3));
    }

    @Test
    void aStaleExpectedVersionIsRefused() {
        store.add("asset", "a1", "asset-old");
        UseCase useCase = useCase();

        assertThrows(IllegalArgumentException.class, () -> useCase.rotate(platform(), true, 2, NOW));
    }

    @Test
    void theActiveVersionMustBeExactlyOneAboveTheNewest() {
        store.add("asset", "a1", "asset-old");
        UseCase useCase = useCase(new CredentialKeyring(Map.of(1, key(1), 3, key(3)), 3));

        assertThrows(IllegalArgumentException.class, () -> useCase.rotate(platform(), true, 1, NOW));
    }

    @Test
    void confirmMustBeExplicit() {
        store.add("asset", "a1", "asset-old");
        UseCase useCase = useCase();

        assertThrows(IllegalArgumentException.class, () -> useCase.rotate(platform(), false, 1, NOW));
    }

    @Test
    void theReadOnlyViewReportsTheCountsPerVersion() {
        store.add("asset", "a1", "asset-old");
        store.add("docker_registry", "r1", "registry-old");
        store.add("tenant_variable", "REGION", "variable-old");
        var view = new ViewCredentialKeyringUseCase(
                        new CredentialKeyring(Map.of(1, key(1), 2, key(2)), 2), store, admins)
                .view(platform());

        assertEquals(2, view.activeVersion());
        assertEquals(2, view.versions().size(), "the ring's version with no rows is listed as a zero");
        assertEquals(1, view.versions().getFirst().version());
        assertEquals(3, view.versions().getFirst().total());
        assertEquals(1, view.versions().getFirst().asset());
        assertEquals(1, view.versions().getFirst().dockerRegistry());
        assertEquals(1, view.versions().getFirst().tenantVariable());
        assertEquals(2, view.versions().get(1).version());
        assertEquals(0, view.versions().get(1).total());
    }

    @Test
    void aCallerWhoIsNotAPlatformAdminIsRefused() {
        store.add("asset", "a1", "asset-old");
        UseCase useCase = useCase();
        Principal outsider = new Principal("00000000-0000-0000-0000-00000000b002", TENANT, Set.of(Role.OWNER));

        assertThrows(AuthorizationException.class, () -> useCase.rotate(outsider, true, 1, NOW));
        assertThrows(
                AuthorizationException.class,
                () -> new ViewCredentialKeyringUseCase(
                                new CredentialKeyring(Map.of(1, key(1), 2, key(2)), 2), store, admins)
                        .view(outsider));
    }

    private UseCase useCase() {
        return useCase(new CredentialKeyring(Map.of(1, key(1), 2, key(2)), 2));
    }

    private UseCase useCase(CredentialKeyring keyring) {
        return new UseCase(new RotateCredentialKeysUseCase(
                store,
                keyring,
                admins,
                new AssetCipher(),
                new RegistryCipher(),
                new RepositoryCipher(),
                new HookCipher(),
                new ChannelCipher(),
                new VariableCipher(),
                new com.lightningpom.core.mcp.McpServerSecretCipher() {
                    @Override
                    public SealedSecret seal(com.lightningpom.core.TenantId tenant, String serverId, String json) {
                        return new SealedSecret("mcp:" + json, 2);
                    }

                    @Override
                    public String open(com.lightningpom.core.TenantId tenant, String serverId, SealedSecret secret) {
                        return secret.ciphertext().substring(4);
                    }
                },
                audit,
                NoTransactionUnitOfWork.INSTANCE,
                new AuditGapCounter()));
    }

    private static Principal platform() {
        return new Principal(ADMIN_ID, TENANT, Set.of(Role.OWNER));
    }

    private static final class ChannelCipher implements AlertChannelCipher {

        @Override
        public SealedSecret seal(AlertChannelConfig config) {
            return new SealedSecret("channel:" + config.endpointHint(), 1);
        }

        @Override
        public AlertChannelConfig open(SealedSecret sealed) {
            return new Webhook("https://example.test/hook", AlertChannelProvider.GENERIC, "secret", 5_000);
        }
    }

    private static final class VariableCipher implements TenantVariableCipher {

        @Override
        public SealedSecret seal(String plaintext) {
            return new SealedSecret("variable-new", 2);
        }

        @Override
        public String open(SealedSecret sealed) {
            return "old";
        }
    }

    private static final class Admins implements PlatformAdminStore {

        private final Set<UUID> ids = new HashSet<>();

        Admins add(UUID id) {
            ids.add(id);
            return this;
        }

        @Override
        public boolean exists(UUID userId) {
            return ids.contains(userId);
        }

        @Override
        public List<UUID> list() {
            return List.copyOf(ids);
        }

        @Override
        public void grant(UUID userId, String actor, Instant now) {
            ids.add(userId);
        }

        @Override
        public void revokeUnlessLast(UUID userId) {
            ids.remove(userId);
        }
    }

    private static byte[] key(int seed) {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) (seed + i);
        }
        return key;
    }

    private record UseCase(RotateCredentialKeysUseCase rotate) {
        RotateCredentialKeysUseCase.Rotation rotate(
                Principal caller, boolean confirm, int expectedVersion, Instant now) {
            return rotate.rotate(caller, confirm, expectedVersion, now);
        }
    }

    private static final class AssetCipher implements AssetSecretCipher {
        @Override
        public SealedSecret seal(AssetCredentials credentials) {
            return new SealedSecret("asset-new", 2);
        }

        @Override
        public AssetCredentials open(SealedSecret sealed) {
            return AssetCredentials.password("old");
        }
    }

    private static final class RegistryCipher implements DockerRegistryCipher {
        @Override
        public SealedSecret seal(DockerRegistryCredentials credentials) {
            return new SealedSecret("registry-new", 2);
        }

        @Override
        public DockerRegistryCredentials open(SealedSecret sealed) {
            return new DockerRegistryCredentials("user", "old");
        }
    }

    private static final class RepositoryCipher implements GitRepositoryCipher {
        @Override
        public SealedSecret seal(GitCredentials credentials) {
            return new SealedSecret("repository-new", 2);
        }

        @Override
        public GitCredentials open(SealedSecret sealed) {
            return new GitCredentials("user", "old", null);
        }
    }

    private static final class HookCipher implements BuildHookCipher {
        @Override
        public SealedSecret seal(String secret) {
            return new SealedSecret("hook-new", 2);
        }

        @Override
        public String open(SealedSecret sealed) {
            return "old";
        }
    }

    private static final class Runs implements CredentialRotationStore {

        private final Map<String, SecretRow> rows = new LinkedHashMap<>();
        private final List<String> calls = new ArrayList<>();

        void add(String table, String handle, String ciphertext) {
            rows.put(table, new SecretRow(table, TENANT, handle, ciphertext, 1));
        }

        @Override
        public void lock() {
            calls.add("lock");
        }

        @Override
        public List<SecretRow> secretRows() {
            calls.add("rows");
            return List.copyOf(rows.values());
        }

        @Override
        public void replace(String table, TenantId tenant, String handle, String ciphertext, int keyVersion) {
            rows.put(table, new SecretRow(table, tenant, handle, ciphertext, keyVersion));
        }

        @Override
        public Map<Integer, VersionCounts> countsByVersion() {
            calls.add("counts");
            Map<Integer, VersionCounts> counts = new TreeMap<>();
            for (SecretRow row : rows.values()) {
                VersionCounts current = counts.getOrDefault(row.keyVersion(), new VersionCounts(0, 0, 0, 0, 0, 0, 0));
                VersionCounts next = switch (row.table()) {
                    case ASSET ->
                        new VersionCounts(
                                current.asset() + 1,
                                current.dockerRegistry(),
                                current.gitRepository(),
                                current.buildHook(),
                                current.alertChannel(),
                                current.tenantVariable(),
                                current.pipelineTrigger());
                    case DOCKER_REGISTRY ->
                        new VersionCounts(
                                current.asset(),
                                current.dockerRegistry() + 1,
                                current.gitRepository(),
                                current.buildHook(),
                                current.alertChannel(),
                                current.tenantVariable(),
                                current.pipelineTrigger());
                    case GIT_REPOSITORY, GIT_REPOSITORY_SVN ->
                        new VersionCounts(
                                current.asset(),
                                current.dockerRegistry(),
                                current.gitRepository() + 1,
                                current.buildHook(),
                                current.alertChannel(),
                                current.tenantVariable(),
                                current.pipelineTrigger());
                    case TENANT_VARIABLE ->
                        new VersionCounts(
                                current.asset(),
                                current.dockerRegistry(),
                                current.gitRepository(),
                                current.buildHook(),
                                current.alertChannel(),
                                current.tenantVariable() + 1,
                                current.pipelineTrigger());
                    case PIPELINE_TRIGGER ->
                        new VersionCounts(
                                current.asset(),
                                current.dockerRegistry(),
                                current.gitRepository(),
                                current.buildHook(),
                                current.alertChannel(),
                                current.tenantVariable(),
                                current.pipelineTrigger() + 1);
                    default ->
                        new VersionCounts(
                                current.asset(),
                                current.dockerRegistry(),
                                current.gitRepository(),
                                current.buildHook() + 1,
                                current.alertChannel(),
                                current.tenantVariable(),
                                current.pipelineTrigger());
                };
                counts.put(row.keyVersion(), next);
            }
            return counts;
        }
    }
}
