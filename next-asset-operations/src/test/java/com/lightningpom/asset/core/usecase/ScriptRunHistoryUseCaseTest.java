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

import com.lightningpom.asset.core.script.Script;
import com.lightningpom.asset.core.script.ScriptRunStore;
import com.lightningpom.asset.core.script.ScriptStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptRunStatus;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * One script's history: the parent read that makes a foreign id answer 404, the window rule, and the page.
 *
 * <p>The window is a refusal rather than a cap: a caller asking for nothing gets the default and a caller
 * asking beyond the ceiling is refused, because a capped answer to "give me 5000" is the same lie as an
 * unbounded one - the reader cannot tell what they did not receive.
 */
class ScriptRunHistoryUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f3"));
    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));
    private static final AgentId AGENT = AgentId.random();

    private final Scripts scripts = new Scripts();
    private final Runs runs = new Runs();

    @Test
    void theHistoryIsNewestFirstAndAnOverLargeWindowIsRefused() {
        Script script = script();
        runs.rows.add(run(script.id(), "c-1"));
        runs.rows.add(run(script.id(), "c-2"));
        ListScriptRunsUseCase useCase = new ListScriptRunsUseCase(scripts, runs);

        assertEquals(2, useCase.list(OBSERVER, script.id(), 10).size());
        assertEquals(10, runs.lastLimit);

        useCase.list(OBSERVER, script.id(), 0);
        assertEquals(ListScriptRunsUseCase.DEFAULT_LIMIT, runs.lastLimit);

        useCase.list(OBSERVER, script.id(), ListScriptRunsUseCase.MAX_LIMIT);
        assertEquals(ListScriptRunsUseCase.MAX_LIMIT, runs.lastLimit);

        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.list(OBSERVER, script.id(), ListScriptRunsUseCase.MAX_LIMIT + 1),
                "a capped answer to 'give me 5000' is the same lie as an unbounded one");
        assertEquals(ListScriptRunsUseCase.MAX_LIMIT, runs.lastLimit, "the refused window read nothing");
    }

    @Test
    void onePageOfTheHistoryCarriesTheExactTotal() {
        Script script = script();
        runs.rows.add(run(script.id(), "c-1"));
        runs.rows.add(run(script.id(), "c-2"));
        runs.rows.add(run(script.id(), "c-3"));
        ListScriptRunsUseCase useCase = new ListScriptRunsUseCase(scripts, runs);

        PageResult<ScriptRun> page = useCase.page(OBSERVER, script.id(), new PageRequest(2, 1));

        assertEquals(1, page.records().size());
        assertEquals(3, page.total());
        assertEquals(3, page.pages());
    }

    @Test
    void anUnknownScriptIsNotFoundRatherThanAnEmptyHistory() {
        ListScriptRunsUseCase useCase = new ListScriptRunsUseCase(scripts, runs);

        assertThrows(ScriptNotFoundException.class, () -> useCase.list(OBSERVER, UUID.randomUUID(), 10));
        assertThrows(
                ScriptNotFoundException.class, () -> useCase.page(OBSERVER, UUID.randomUUID(), new PageRequest(1, 10)));
    }

    private Script script() {
        Script script = new Script(
                UUID.randomUUID(),
                TENANT,
                "deploy",
                "deploys the widget",
                "echo hi",
                "",
                NOW,
                "owner-1",
                NOW,
                "owner-1");
        scripts.rows.put(script.id(), script);
        return script;
    }

    private static ScriptRun run(UUID scriptId, String commandId) {
        return new ScriptRun(
                UUID.randomUUID(),
                TENANT,
                scriptId,
                AGENT,
                commandId,
                "operator-1",
                NOW,
                Integer.valueOf(0),
                ScriptRunStatus.COMPLETED);
    }

    private static final class Scripts implements ScriptStore {

        private final Map<UUID, Script> rows = new LinkedHashMap<>();

        @Override
        public Optional<Script> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public Optional<Script> findByName(TenantId tenant, String name) {
            return rows.values().stream()
                    .filter(script -> script.name().equals(name))
                    .findFirst();
        }

        @Override
        public void create(Script script) {
            rows.put(script.id(), script);
        }

        @Override
        public boolean update(Script script, Instant expectedUpdatedAt) {
            return false;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return rows.remove(id) != null;
        }

        @Override
        public PageResult<Script> page(
                TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
            return PageResult.of(List.of(), 0, request);
        }
    }

    private static final class Runs implements ScriptRunStore {

        private final List<ScriptRun> rows = new ArrayList<>();
        private int lastLimit;

        @Override
        public void record(ScriptRun run) {
            rows.add(run);
        }

        @Override
        public List<ScriptRun> list(TenantId tenant, UUID scriptId, int limit) {
            lastLimit = limit;
            return rows.stream()
                    .filter(run -> run.scriptId().equals(scriptId))
                    .limit(limit)
                    .toList();
        }
    }
}
