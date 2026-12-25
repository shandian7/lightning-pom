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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptNameTakenException;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.page.PageSlices;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.core.usecase.ScriptConcurrentUpdateException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The script library's use cases, asked about the two things a store double cannot answer on its own: who is
 * allowed to do it, and what lands in the chain beside the row.
 *
 * <p>The body is stored as written and the chain records its length, not its text — a script body can name
 * paths and hosts on a customer machine, and the chain is readable by roles that may not run anything.
 */
class ScriptUseCaseTest {

    private static final Instant BASE_INSTANT = Instant.parse("2026-11-11T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    /** Runs the work inline: these cases ask about the decision, not about the transaction manager. */
    private static final UnitOfWork DIRECT = NoTransactionUnitOfWork.INSTANCE;

    private static Principal principal(Role role) {
        return new Principal("operator-1", TENANT, Set.of(role));
    }

    @Test
    void creatingAScriptWritesTheRowAndOneChainEventInTheSameUnitOfWork() {
        FakeStore store = new FakeStore();
        RecordingAudit chain = new RecordingAudit();
        CreateScriptUseCase useCase = new CreateScriptUseCase(store, chain, DIRECT);

        Script created = useCase.create(
                principal(Role.OWNER), "deploy", "notes", "echo hi", ScriptKind.SHELL, "--fast", BASE_INSTANT);

        assertEquals("deploy", created.name());
        assertEquals("echo hi", store.rows.get(created.id()).body());
        assertEquals(1, chain.events.size(), "the row and its event are one decision, not two");
        assertEquals("script.create", chain.events.getFirst().action());
        assertEquals("script/" + created.id(), chain.events.getFirst().target());
        assertFalse(
                chain.events.getFirst().detail().contains("echo hi"),
                "the chain records the body's length, not its text");
    }

    @Test
    void anObserverMayReadTheLibraryButNotWriteIt() {
        FakeStore store = new FakeStore();
        RecordingAudit chain = new RecordingAudit();
        CreateScriptUseCase create = new CreateScriptUseCase(store, chain, DIRECT);
        ListScriptsUseCase read = new ListScriptsUseCase(store);

        assertThrows(
                AuthorizationException.class,
                () -> create.create(principal(Role.OBSERVER), "x", "", "echo", ScriptKind.SHELL, "", BASE_INSTANT));
        Script created = create.create(principal(Role.OPERATOR), "x", "", "echo", ScriptKind.SHELL, "", BASE_INSTANT);

        assertEquals(
                1,
                read.page(principal(Role.OBSERVER), null, PageRequest.of(1, 20))
                        .records()
                        .size());
        assertEquals(
                created.id(), read.find(principal(Role.OBSERVER), created.id()).id());
    }

    @Test
    void aSelfScopeHidesSomebodyElsesScript() {
        FakeStore store = new FakeStore();
        Script mine = new Script(
                UUID.randomUUID(),
                TENANT,
                "mine",
                "",
                "echo",
                "",
                BASE_INSTANT,
                "operator-1",
                BASE_INSTANT,
                "operator-1");
        Script other = new Script(
                UUID.randomUUID(), TENANT, "other", "", "echo", "", BASE_INSTANT, "other-1", BASE_INSTANT, "other-1");
        store.rows.put(mine.id(), mine);
        store.rows.put(other.id(), other);
        PermissionContext.set(new PermissionSnapshot(
                Set.of(Action.READ_SCRIPTS),
                Set.of("scripts"),
                Set.of(),
                Map.of(ResourceType.SCRIPT, new ResolvedScope(false, true, Set.of())),
                false,
                List.of()));
        try {
            ListScriptsUseCase read = new ListScriptsUseCase(store);
            assertEquals(
                    1,
                    read.page(principal(Role.OPERATOR), null, PageRequest.of(1, 20))
                            .records()
                            .size());
            assertEquals(
                    mine.id(), read.find(principal(Role.OPERATOR), mine.id()).id());
            assertThrows(ScriptNotFoundException.class, () -> read.find(principal(Role.OPERATOR), other.id()));
        } finally {
            PermissionContext.clear();
        }
    }

    @Test
    void anotherTenantsScriptIsNotFoundRatherThanReadable() {
        FakeStore store = new FakeStore();
        Script mine =
                new Script(UUID.randomUUID(), TENANT, "mine", "", "echo", "", BASE_INSTANT, "a", BASE_INSTANT, "a");
        store.rows.put(mine.id(), mine);
        TenantId other = new TenantId(UUID.randomUUID());
        Script theirs =
                new Script(UUID.randomUUID(), other, "theirs", "", "echo", "", BASE_INSTANT, "b", BASE_INSTANT, "b");
        store.rows.put(theirs.id(), theirs);
        ListScriptsUseCase read = new ListScriptsUseCase(store);

        assertThrows(
                ScriptNotFoundException.class,
                () -> read.find(new Principal("operator-1", TENANT, Set.of(Role.OWNER)), theirs.id()));
        assertEquals(
                1,
                read.page(new Principal("operator-1", TENANT, Set.of(Role.OWNER)), null, PageRequest.of(1, 20))
                        .records()
                        .size());
    }

    @Test
    void anUpdateThatLostTheRaceIsRefusedAndWritesNothing() {
        FakeStore store = new FakeStore();
        RecordingAudit chain = new RecordingAudit();
        CreateScriptUseCase create = new CreateScriptUseCase(store, chain, DIRECT);
        UpdateScriptUseCase update = new UpdateScriptUseCase(store, chain, DIRECT);
        Script created = create.create(principal(Role.OWNER), "s", "", "echo one", ScriptKind.SHELL, "", BASE_INSTANT);
        int before = chain.events.size();

        assertThrows(
                ScriptConcurrentUpdateException.class,
                () -> update.update(
                        principal(Role.OWNER),
                        created.id(),
                        "s",
                        "",
                        "echo two",
                        ScriptKind.SHELL,
                        "",
                        BASE_INSTANT.minusSeconds(1),
                        BASE_INSTANT.plusSeconds(5)));

        assertEquals("echo one", store.rows.get(created.id()).body(), "the loser must not overwrite the winner");
        assertEquals(before, chain.events.size(), "a refused update writes no event");
    }

    @Test
    void anUpdateWithTheRightSnapshotReplacesTheBodyAndKeepsTheCreationFacts() {
        FakeStore store = new FakeStore();
        RecordingAudit chain = new RecordingAudit();
        CreateScriptUseCase create = new CreateScriptUseCase(store, chain, DIRECT);
        UpdateScriptUseCase update = new UpdateScriptUseCase(store, chain, DIRECT);
        Script created = create.create(principal(Role.OWNER), "s", "", "echo one", ScriptKind.SHELL, "", BASE_INSTANT);

        Script next = update.update(
                principal(Role.OWNER),
                created.id(),
                "s2",
                "d",
                "echo two",
                ScriptKind.SHELL,
                "--x",
                BASE_INSTANT,
                BASE_INSTANT.plusSeconds(5));

        assertEquals("echo two", next.body());
        assertEquals(BASE_INSTANT, next.createdAt(), "the creation instant is not the edit instant");
        assertEquals("operator-1", next.createdBy());
        assertEquals(BASE_INSTANT.plusSeconds(5), next.updatedAt());
        assertEquals("script.update", chain.events.getLast().action());
    }

    @Test
    void deletingRemovesTheRowAndKeepsTheDeletionInTheChain() {
        FakeStore store = new FakeStore();
        RecordingAudit chain = new RecordingAudit();
        CreateScriptUseCase create = new CreateScriptUseCase(store, chain, DIRECT);
        ScriptTriggerUseCaseTest.FakeTriggers triggers = new ScriptTriggerUseCaseTest.FakeTriggers();
        DeleteScriptUseCase delete = new DeleteScriptUseCase(store, triggers, chain, DIRECT);
        Script created = create.create(principal(Role.OWNER), "s", "", "echo", ScriptKind.SHELL, "", BASE_INSTANT);

        assertTrue(delete.delete(principal(Role.OWNER), created.id(), BASE_INSTANT.plusSeconds(1)));
        assertFalse(store.rows.containsKey(created.id()));
        assertEquals("script.delete", chain.events.getLast().action());
        assertEquals(
                List.of(created.id()),
                triggers.closedForScript,
                "deleting the script closes its public doors in the same transaction");
        assertFalse(
                delete.delete(principal(Role.OWNER), created.id(), BASE_INSTANT.plusSeconds(2)),
                "a second delete reports that there was nothing to delete");
    }

    @Test
    void aDuplicateNameIsRefusedByTheStoreAndSurfacesAsItsOwnException() {
        FakeStore store = new FakeStore();
        CreateScriptUseCase create = new CreateScriptUseCase(store, new RecordingAudit(), DIRECT);
        create.create(principal(Role.OWNER), "same", "", "echo", ScriptKind.SHELL, "", BASE_INSTANT);

        assertThrows(
                ScriptNameTakenException.class,
                () -> create.create(principal(Role.OWNER), "same", "", "echo", ScriptKind.SHELL, "", BASE_INSTANT));
    }

    @Test
    void theBodyAndNameCeilingsAreRefusedBeforeAnyWrite() {
        FakeStore store = new FakeStore();
        CreateScriptUseCase create = new CreateScriptUseCase(store, new RecordingAudit(), DIRECT);

        assertThrows(
                IllegalArgumentException.class,
                () -> create.create(
                        principal(Role.OWNER),
                        "n".repeat(Script.MAX_NAME_CHARS + 1),
                        "",
                        "echo",
                        ScriptKind.SHELL,
                        "",
                        BASE_INSTANT));
        assertThrows(
                IllegalArgumentException.class,
                () -> create.create(
                        principal(Role.OWNER),
                        "n",
                        "",
                        "x".repeat(Script.MAX_BODY_CHARS + 1),
                        ScriptKind.SHELL,
                        "",
                        BASE_INSTANT));
        assertThrows(
                IllegalArgumentException.class,
                () -> create.create(principal(Role.OWNER), "n", "", "   ", ScriptKind.SHELL, "", BASE_INSTANT));
        assertTrue(store.rows.isEmpty(), "a refused script never reached the store");
    }

    /** A map-shaped store with the same rules the JDBC adapter enforces, so the use cases are asked alone. */
    private static final class FakeStore implements ScriptStore {

        private final Map<UUID, Script> rows = new LinkedHashMap<>();

        @Override
        public PageResult<Script> page(
                TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
            return PageSlices.of(list(tenant), s -> scope.allows(s.id(), s.createdBy(), callerId), request);
        }

        /** Not a port method: this is the double's own list, the one {@link #page} slices. */
        public List<Script> list(TenantId tenant) {
            return rows.values().stream().filter(s -> s.tenant().equals(tenant)).toList();
        }

        @Override
        public Optional<Script> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id)).filter(s -> s.tenant().equals(tenant));
        }

        @Override
        public Optional<Script> findByName(TenantId tenant, String name) {
            return rows.values().stream()
                    .filter(s -> s.tenant().equals(tenant) && s.name().equals(name))
                    .findFirst();
        }

        @Override
        public void create(Script script) {
            if (findByName(script.tenant(), script.name()).isPresent()) {
                throw new ScriptNameTakenException("a script named " + script.name() + " already exists");
            }
            rows.put(script.id(), script);
        }

        @Override
        public boolean update(Script script, Instant expectedUpdatedAt) {
            Script current = rows.get(script.id());
            if (current == null
                    || !current.tenant().equals(script.tenant())
                    || !current.updatedAt().equals(expectedUpdatedAt)) {
                return false;
            }
            if (findByName(script.tenant(), script.name())
                    .filter(s -> !s.id().equals(script.id()))
                    .isPresent()) {
                throw new ScriptNameTakenException("a script named " + script.name() + " already exists");
            }
            rows.put(script.id(), script);
            return true;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            Script current = rows.get(id);
            if (current == null || !current.tenant().equals(tenant)) {
                return false;
            }
            rows.remove(id);
            return true;
        }
    }
}
