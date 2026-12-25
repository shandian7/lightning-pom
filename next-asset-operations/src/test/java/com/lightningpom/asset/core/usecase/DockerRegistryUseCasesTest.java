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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.docker.DockerRegistryNotFoundException;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.core.usecase.DeleteDockerRegistryUseCase;
import com.lightningpom.core.usecase.ListDockerRegistriesUseCase;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The registry half: owners record and forget, operators read, and the secret never leaves the cipher. */
class DockerRegistryUseCasesTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e1"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_000_000L);
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));

    @Test
    void anOwnerRecordsAHostAndTheChainNamesItWithoutTheSecret() {
        RecordingAudit audit = new RecordingAudit();
        Registries registries = new Registries();
        CreateDockerRegistryUseCase useCase =
                new CreateDockerRegistryUseCase(registries, new FakeCipher(), audit, NoTransactionUnitOfWork.INSTANCE);

        DockerRegistry created = useCase.create(OWNER, TENANT, " Registry.Example.com ", "ops", "hunter2", NOW);

        assertEquals("registry.example.com", created.host(), "the host is normalized before it becomes a key");
        assertEquals("ops", created.username());
        assertEquals("sealed:ops:hunter2", created.secret().ciphertext());
        assertEquals(1, registries.rows.size());
        assertEquals(1, audit.events.size());
        AuditEvent event = audit.events.getFirst();
        assertEquals("docker.registry.create", event.action());
        assertEquals("registry/registry.example.com", event.target());
        assertEquals("host=registry.example.com username=ops", event.detail());
    }

    /**
     * The registry record keeps the same ceilings the git credentials keep: the request body's own ceiling
     * is far past what a registry secret is, and the envelope would have sealed, stored and decrypted
     * whatever arrived. The refusal is at the constructor, so every writer passes it.
     */
    @Test
    void registryCredentialsPastTheirCeilingsAreRefusedBeforeSealing() {
        Registries registries = new Registries();
        CreateDockerRegistryUseCase useCase = new CreateDockerRegistryUseCase(
                registries, new FakeCipher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(OWNER, TENANT, "registry.example.com", "x".repeat(129), "hunter2", NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(OWNER, TENANT, "registry.example.com", "ops", "s".repeat(4_097), NOW));
        assertEquals(0, registries.rows.size(), "a refused credential writes no row, let alone a sealed one");
    }

    @Test
    void aPortOutsideTheSixteenBitRangeIsRefusedAndAValidOneNormalizes() {
        Registries registries = new Registries();
        CreateDockerRegistryUseCase useCase = new CreateDockerRegistryUseCase(
                registries, new FakeCipher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(OWNER, TENANT, "registry.example.com:65536", "ops", "hunter2", NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(OWNER, TENANT, "registry.example.com:99999", "ops", "hunter2", NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(OWNER, TENANT, "registry.example.com:0", "ops", "hunter2", NOW));
        assertEquals(0, registries.rows.size());

        DockerRegistry valid = useCase.create(OWNER, TENANT, "registry.example.com:5000", "ops", "hunter2", NOW);
        assertEquals("registry.example.com:5000", valid.host());
    }

    @Test
    void anOperatorListsButOnlyAnOwnerMayRecordOrForget() {
        Registries registries = new Registries();
        ListDockerRegistriesUseCase list = new ListDockerRegistriesUseCase(registries);
        CreateDockerRegistryUseCase create = new CreateDockerRegistryUseCase(
                registries, new FakeCipher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        DeleteDockerRegistryUseCase delete =
                new DeleteDockerRegistryUseCase(registries, new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        create.create(OWNER, TENANT, "registry.example.com", "ops", "hunter2", NOW);
        assertEquals(1, list.list(OPERATOR, TENANT).size());
        assertThrows(AuthorizationException.class, () -> list.list(OBSERVER, TENANT));
        assertThrows(
                AuthorizationException.class,
                () -> create.create(OPERATOR, TENANT, "other.example.com", "ops", "hunter2", NOW));
        assertThrows(
                AuthorizationException.class,
                () -> delete.delete(OPERATOR, TENANT, registries.rows.getFirst().id(), NOW));
    }

    @Test
    void deleteNamesTheHostItRemovedAndRefusesAnIdThisTenantDoesNotHave() {
        RecordingAudit audit = new RecordingAudit();
        Registries registries = new Registries();
        CreateDockerRegistryUseCase create = new CreateDockerRegistryUseCase(
                registries, new FakeCipher(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);
        DockerRegistry created = create.create(OWNER, TENANT, "registry.example.com", "ops", "hunter2", NOW);
        DeleteDockerRegistryUseCase delete =
                new DeleteDockerRegistryUseCase(registries, audit, NoTransactionUnitOfWork.INSTANCE);

        delete.delete(OWNER, TENANT, created.id(), NOW);

        assertTrue(registries.rows.isEmpty());
        assertEquals("docker.registry.delete", audit.events.getFirst().action());
        assertEquals("host=registry.example.com", audit.events.getFirst().detail());
        assertThrows(DockerRegistryNotFoundException.class, () -> delete.delete(OWNER, TENANT, UUID.randomUUID(), NOW));
    }

    private static final class FakeCipher implements DockerRegistryCipher {

        @Override
        public SealedSecret seal(DockerRegistryCredentials credentials) {
            return new SealedSecret("sealed:" + credentials.username() + ":" + credentials.secret(), 1);
        }

        @Override
        public DockerRegistryCredentials open(SealedSecret sealed) {
            String[] parts = sealed.ciphertext().split(":", 3);
            return new DockerRegistryCredentials(parts[1], parts[2]);
        }
    }

    private static final class Registries implements DockerRegistryStore {

        private final List<DockerRegistry> rows = new ArrayList<>();

        @Override
        public List<DockerRegistry> list(TenantId tenant) {
            return rows.stream().filter(row -> row.tenant().equals(tenant)).toList();
        }

        @Override
        public Optional<DockerRegistry> find(TenantId tenant, UUID id) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.id().equals(id))
                    .findFirst();
        }

        @Override
        public Optional<DockerRegistry> findByHost(TenantId tenant, String host) {
            return rows.stream()
                    .filter(row -> row.tenant().equals(tenant) && row.host().equals(host))
                    .findFirst();
        }

        @Override
        public void create(DockerRegistry registry) {
            rows.add(registry);
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return rows.removeIf(row -> row.tenant().equals(tenant) && row.id().equals(id));
        }
    }

    static final class RecordingAudit implements AuditRecorder {

        final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
