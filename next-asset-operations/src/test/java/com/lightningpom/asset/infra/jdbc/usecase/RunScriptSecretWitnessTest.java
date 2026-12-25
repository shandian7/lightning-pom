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
package com.lightningpom.asset.infra.jdbc.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.usecase.CreateScriptUseCase;
import com.lightningpom.asset.core.usecase.RunScriptUseCase;
import com.lightningpom.asset.infra.jdbc.script.JdbcScriptRunStore;
import com.lightningpom.asset.infra.jdbc.script.JdbcScriptStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.asset.JdbcAssetStore;
import com.lightningpom.platform.infra.jdbc.audit.JdbcAuditRecorder;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/**
 * The plaintext-secret promise on the real engine: after a run, the script row, the asset row and every chain
 * row are read back from SQLite and none of them carries the credential, while the command the machine would
 * have received does.
 *
 * <p>The store and the chain are the shipped adapters, not doubles. That is the point of this test: a use-case
 * fake can only prove what the use case passes to its collaborators, and the promise is about what lands on
 * disk.
 */
class RunScriptSecretWitnessTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-11-11T11:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();
    private static final String SECRET = "s3cr3t!with spaces";

    @Test
    void thePlaintextReachesTheCommandButNeitherTheTablesNorTheChain(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("run.db"))) {
            JdbcScriptStore scripts = new JdbcScriptStore(fixture.jdbc());
            JdbcScriptRunStore runs = new JdbcScriptRunStore(fixture.jdbc());
            JdbcAssetStore assets = new JdbcAssetStore(fixture.jdbc());
            JdbcAuditRecorder audit = new JdbcAuditRecorder(fixture.jdbc(), DatabaseVendor.SQLITE);
            SpringUnitOfWork unitOfWork = new SpringUnitOfWork(new DataSourceTransactionManager(fixture.dataSource()));
            RecordingGateway gateway = new RecordingGateway();

            Principal owner = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
            Script script = new CreateScriptUseCase(scripts, audit, unitOfWork)
                    .create(owner, "deploy", "", "printf '%s\\n' ${dbPass}", ScriptKind.SHELL, "", BASE_INSTANT);
            Asset asset = seed(assets, "edge-1");

            new RunScriptUseCase(
                            scripts,
                            runs,
                            assets,
                            new FixedCipher(),
                            new DispatchCommandUseCase(new FixedAgentStore(), gateway, audit, unitOfWork),
                            audit,
                            unitOfWork)
                    .run(
                            owner,
                            script.id(),
                            AGENT,
                            Map.of(),
                            Map.of("dbPass", asset.id().toString()),
                            10_000L,
                            BASE_INSTANT);

            assertEquals(
                    "printf '%s\\n' 's3cr3t!with spaces'",
                    gateway.last.argv().get(2),
                    "the machine receives the expanded body, which is the only place the credential exists");
            assertEquals(
                    "printf '%s\\n' ${dbPass}",
                    scripts.find(TENANT, script.id()).orElseThrow().body(),
                    "the stored template is unchanged by the run");

            List<Map<String, Object>> rows =
                    fixture.jdbc().queryForList("SELECT name, description, default_args, body FROM script");
            assertEquals(1, rows.size());
            rows.forEach(row -> row.values()
                    .forEach(value -> assertFalse(
                            String.valueOf(value).contains(SECRET), "a script column carries the plaintext: " + row)));

            Map<String, Object> assetRow = fixture.jdbc()
                    .queryForMap(
                            "SELECT name, host, username, secret_ciphertext FROM asset WHERE id = ?",
                            asset.id().toString());
            assetRow.forEach((column, value) -> assertFalse(
                    String.valueOf(value).contains(SECRET),
                    "the asset's " + column + " column carries the plaintext: " + assetRow));

            List<Map<String, Object>> runRows = fixture.jdbc()
                    .queryForList("SELECT id, script_id, agent_id, command_id, actor, status FROM script_run");
            assertEquals(1, runRows.size(), "one run, one history row");
            assertEquals("COMPLETED", runRows.getFirst().get("status"));
            runRows.forEach(row -> row.values()
                    .forEach(value -> assertFalse(
                            String.valueOf(value).contains(SECRET), "the run row carries the plaintext: " + row)));

            List<String> details =
                    fixture.jdbc().queryForList("SELECT detail FROM audit_event ORDER BY seq", String.class);
            assertTrue(
                    details.stream().anyMatch(detail -> detail.contains("argvRedacted=script/" + script.id())),
                    "the dispatch row says why it has no argv: " + details);
            assertTrue(
                    details.stream().anyMatch(detail -> detail.contains("secrets=1")),
                    "the run row records the count: " + details);
            details.forEach(
                    detail -> assertFalse(detail.contains(SECRET), "a chain row carries the plaintext: " + detail));
        }
    }

    private static Asset seed(AssetStore assets, String name) {
        Asset asset = new Asset(
                UUID.randomUUID(),
                TENANT,
                name,
                "10.0.0.1",
                22,
                "ops",
                AssetAuthType.PASSWORD,
                new SealedSecret("sealed-1", 1),
                null,
                "",
                BASE_INSTANT,
                "owner-1",
                BASE_INSTANT,
                "owner-1");
        assets.create(asset);
        return asset;
    }

    private static final class FixedCipher implements AssetSecretCipher {

        @Override
        public SealedSecret seal(AssetCredentials credentials) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AssetCredentials open(SealedSecret sealed) {
            return AssetCredentials.password(SECRET);
        }
    }

    private static final class RecordingGateway implements CommandGateway {

        private CommandExecutionSpec last;

        @Override
        public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
            last = spec;
            return new CommandResult(
                    spec.commandId(),
                    0,
                    CommandResult.EMPTY_SHA256,
                    12,
                    CommandResult.EMPTY_SHA256,
                    0,
                    false,
                    false,
                    false);
        }

        @Override
        public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void disconnect(AgentId agent, String reason) {}
    }

    private static final class FixedAgentStore implements AgentStore {

        private final AgentRecord agent =
                new AgentRecord(AGENT, TENANT, "edge-1", "00", "1.0", BASE_INSTANT, BASE_INSTANT, null);

        @Override
        public void save(AgentRecord ignored) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return tenant.equals(TENANT) && id.equals(AGENT) ? Optional.of(agent) : Optional.empty();
        }

        @Override
        public Optional<AgentRecord> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public List<AgentRecord> list(TenantId tenant) {
            return List.of();
        }

        @Override
        public List<AgentRecord> listRunners(TenantId tenant) {
            return List.of();
        }

        @Override
        public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {}

        @Override
        public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
            return Optional.empty();
        }
    }
}
