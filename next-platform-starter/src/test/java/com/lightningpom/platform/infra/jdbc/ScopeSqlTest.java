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
package com.lightningpom.platform.infra.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.security.ResolvedScope;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The five scope shapes of {@code the public API contract} §1.5, as SQL rather than as prose. */
class ScopeSqlTest {

    private static final String CALLER = "11111111-1111-1111-1111-111111111111";

    @Test
    void aTenantWideScopeIsNoFilter() {
        ScopeSql sql = ScopeSql.of(ResolvedScope.all(), CALLER, "id", "created_by");
        assertEquals("1 = 1", sql.sql());
        assertEquals(List.of(), sql.args());
    }

    @Test
    void anEmptyScopeMatchesNothing() {
        ScopeSql sql = ScopeSql.of(ResolvedScope.empty(), CALLER, "id", "created_by");
        assertEquals("1 = 0", sql.sql());
        assertEquals(List.of(), sql.args());
    }

    @Test
    void selfBindsTheCallerToTheOwnerColumn() {
        ScopeSql sql = ScopeSql.of(new ResolvedScope(false, true, Set.of()), CALLER, "id", "created_by");
        assertEquals("(created_by = ?)", sql.sql());
        assertEquals(List.of(CALLER), sql.args());
    }

    @Test
    void selfWithoutAnOwnerColumnContributesNothing() {
        ScopeSql sql = ScopeSql.of(new ResolvedScope(false, true, Set.of()), CALLER, "id", null);
        assertEquals("1 = 0", sql.sql(), "SELF on a resource that has no owner column must not widen to all rows");
    }

    @Test
    void customIdsAreBoundInAStableOrder() {
        UUID first = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID second = UUID.fromString("00000000-0000-0000-0000-000000000002");
        ScopeSql sql = ScopeSql.of(new ResolvedScope(false, false, Set.of(second, first)), CALLER, "id", "created_by");
        assertEquals("(id IN (?, ?))", sql.sql());
        assertEquals(List.of(first.toString(), second.toString()), sql.args());
    }

    @Test
    void selfAndCustomCombineWithOr() {
        UUID id = UUID.fromString("00000000-0000-0000-0000-000000000001");
        ScopeSql sql = ScopeSql.of(new ResolvedScope(false, true, Set.of(id)), CALLER, "id", "user_id");
        assertEquals("(user_id = ? OR id IN (?))", sql.sql());
        assertEquals(List.of(CALLER, id.toString()), sql.args());
    }

    @Test
    void aCustomScopeWithoutAnIdColumnIsAProgrammingError() {
        UUID id = UUID.fromString("00000000-0000-0000-0000-000000000001");
        assertThrows(
                IllegalArgumentException.class,
                () -> ScopeSql.of(new ResolvedScope(false, false, Set.of(id)), CALLER, null, null));
    }
}
