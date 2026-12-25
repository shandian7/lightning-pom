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
package com.lightningpom.system.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.core.usecase.DeleteTenantVariableUseCase;
import com.lightningpom.core.usecase.ListTenantVariablesUseCase;
import com.lightningpom.core.usecase.SetTenantVariableUseCase;
import com.lightningpom.core.variable.TenantVariable;
import com.lightningpom.core.variable.TenantVariableCipher;
import com.lightningpom.core.variable.TenantVariableStore;
import com.lightningpom.system.core.variable.StoredTenantVariables;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The tenant variable set: who may write it, what the chain records, and which value wins when the same
 * name exists in two places.
 */
class TenantVariableUseCaseTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-11-18T13:30:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final String OWNER = UUID.randomUUID().toString();

    @Test
    void anOwnerWritesAndTheChainRecordsTheNameNotTheValue() {
        Fixture fixture = new Fixture();
        fixture.set.set(fixture.owner(), "DB_HOST", "db.internal", false, BASE_INSTANT);

        AuditEvent event = fixture.audit.byAction(SetTenantVariableUseCase.ACTION);
        assertTrue(event.detail().contains("variable=DB_HOST"), event.detail());
        assertTrue(event.detail().contains("secret=false"), event.detail());
        assertTrue(event.detail().contains("replace=false"), event.detail());
        assertFalse(event.detail().contains("db.internal"), "the value never enters the chain");
    }

    @Test
    void aSecretIsSealedBeforeTheRowIsWritten() {
        Fixture fixture = new Fixture();
        fixture.set.set(fixture.owner(), "TOKEN", "plain-token", true, BASE_INSTANT);

        TenantVariable stored = fixture.store.find(TENANT, "TOKEN").orElseThrow();
        assertTrue(stored.isSecret());
        assertEquals("sealed:plain-token", stored.sealed().ciphertext());
        assertEquals(null, stored.plainValue());
        assertTrue(
                fixture.audit.byAction(SetTenantVariableUseCase.ACTION).detail().contains("secret=true"));
    }

    @Test
    void aSecondWriteReplacesTheValueButKeepsWhenTheNameAppeared() {
        Fixture fixture = new Fixture();
        fixture.set.set(fixture.owner(), "DB_HOST", "old", false, BASE_INSTANT);
        fixture.set.set(fixture.owner(), "DB_HOST", "new", false, BASE_INSTANT.plusSeconds(60));

        TenantVariable stored = fixture.store.find(TENANT, "DB_HOST").orElseThrow();
        assertEquals("new", stored.plainValue());
        assertEquals(BASE_INSTANT, stored.createdAt(), "the first sighting of the name survives a replace");
        assertEquals(BASE_INSTANT.plusSeconds(60), stored.updatedAt());
        assertTrue(
                fixture.audit.byAction(SetTenantVariableUseCase.ACTION).detail().contains("replace=true"));
    }

    @Test
    void anOperatorCannotReadWriteOrDeleteTheSet() {
        Fixture fixture = new Fixture();
        Principal operator = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OPERATOR));

        assertThrows(AuthorizationException.class, () -> fixture.list.page(operator, PageRequest.of(1, 20)));
        assertThrows(
                AuthorizationException.class, () -> fixture.set.set(operator, "DB_HOST", "x", false, BASE_INSTANT));
        assertThrows(AuthorizationException.class, () -> fixture.delete.delete(operator, "DB_HOST", BASE_INSTANT));
        assertTrue(fixture.store.rows.isEmpty());
    }

    @Test
    void theReadShowsNamesAndNeverValues() {
        Fixture fixture = new Fixture();
        fixture.set.set(fixture.owner(), "DB_HOST", "db.internal", false, BASE_INSTANT);
        fixture.set.set(fixture.owner(), "TOKEN", "plain-token", true, BASE_INSTANT);

        PageResult<TenantVariable> page = fixture.list.page(fixture.owner(), PageRequest.of(1, 20));

        assertEquals(
                List.of("DB_HOST", "TOKEN"),
                page.records().stream().map(TenantVariable::key).toList());
        assertEquals(
                List.of(false, true),
                page.records().stream().map(TenantVariable::isSecret).toList());
    }

    @Test
    void theResolverOpensSecretsAndLeavesPlaintextAlone() {
        Fixture fixture = new Fixture();
        fixture.set.set(fixture.owner(), "DB_HOST", "db.internal", false, BASE_INSTANT);
        fixture.set.set(fixture.owner(), "TOKEN", "plain-token", true, BASE_INSTANT);

        Map<String, String> values = new StoredTenantVariables(fixture.store, fixture.cipher).values(TENANT);

        assertEquals(Map.of("DB_HOST", "db.internal", "TOKEN", "plain-token"), values);
    }

    @Test
    void aNameOutsideThePlaceholderRuleIsRefusedBeforeTheRowExists() {
        Fixture fixture = new Fixture();
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.set.set(fixture.owner(), "not a name", "x", false, BASE_INSTANT));
        assertTrue(fixture.store.rows.isEmpty());
    }

    @Test
    void deletingSaysWhetherThisCallRemovedTheRow() {
        Fixture fixture = new Fixture();
        fixture.set.set(fixture.owner(), "DB_HOST", "db.internal", false, BASE_INSTANT);

        assertTrue(fixture.delete.delete(fixture.owner(), "DB_HOST", BASE_INSTANT.plusSeconds(1)));
        assertFalse(fixture.delete.delete(fixture.owner(), "DB_HOST", BASE_INSTANT.plusSeconds(2)));
        assertTrue(fixture.audit
                .byAction(DeleteTenantVariableUseCase.ACTION)
                .detail()
                .contains("removed="));
    }

    private static final class Fixture {

        final Store store = new Store();
        final FixedCipher cipher = new FixedCipher();
        final RecordingAudit audit = new RecordingAudit();
        final ListTenantVariablesUseCase list = new ListTenantVariablesUseCase(store);
        final SetTenantVariableUseCase set =
                new SetTenantVariableUseCase(store, cipher, audit, NoTransactionUnitOfWork.INSTANCE);
        final DeleteTenantVariableUseCase delete =
                new DeleteTenantVariableUseCase(store, audit, NoTransactionUnitOfWork.INSTANCE);

        Principal owner() {
            return new Principal(OWNER, TENANT, Set.of(Role.OWNER));
        }
    }

    private static final class Store implements TenantVariableStore {

        private final Map<String, TenantVariable> rows = new LinkedHashMap<>();

        @Override
        public PageResult<TenantVariable> page(TenantId tenant, PageRequest request) {
            List<TenantVariable> visible = rows.values().stream()
                    .filter(row -> row.tenant().equals(tenant))
                    .sorted(Comparator.comparing(TenantVariable::key))
                    .toList();
            return PageResult.of(visible, visible.size(), request);
        }

        @Override
        public List<TenantVariable> listAll(TenantId tenant) {
            return rows.values().stream()
                    .filter(row -> row.tenant().equals(tenant))
                    .sorted(Comparator.comparing(TenantVariable::key))
                    .toList();
        }

        @Override
        public Optional<TenantVariable> find(TenantId tenant, String key) {
            return Optional.ofNullable(rows.get(key)).filter(row -> row.tenant().equals(tenant));
        }

        @Override
        public void save(TenantVariable variable) {
            rows.put(variable.key(), variable);
        }

        @Override
        public boolean delete(TenantId tenant, String key) {
            TenantVariable row = rows.get(key);
            if (row == null || !row.tenant().equals(tenant)) {
                return false;
            }
            rows.remove(key);
            return true;
        }
    }

    /** A stand-in envelope: the assertions care about the boundary, not about AES. */
    private static final class FixedCipher implements TenantVariableCipher {

        @Override
        public SealedSecret seal(String plaintext) {
            return new SealedSecret("sealed:" + plaintext, 1);
        }

        @Override
        public String open(SealedSecret sealed) {
            return sealed.ciphertext().substring("sealed:".length());
        }
    }

    private static final class RecordingAudit implements AuditRecorder {

        final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        AuditEvent byAction(String action) {
            return events.stream()
                    .filter(event -> event.action().equals(action))
                    .reduce((first, second) -> second)
                    .orElseThrow(() -> new AssertionError("no event for " + action));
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
