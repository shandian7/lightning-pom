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

import com.lightningpom.core.security.ResolvedScope;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The SQL predicate a {@link ResolvedScope} stands for.
 *
 * <p>The five shapes are: tenant-wide is no filter, SELF is the owner column, CUSTOM is the id set, the
 * two combine with {@code OR}, and an empty scope is {@code 1 = 0}. The query builder turns the value
 * into SQL once; until now the lists filtered in memory instead, which is indistinguishable on a full read
 * and wrong on a page -
 * a page of twenty rows filtered down to three is not a page of three.
 *
 * <p>{@code idColumn} and {@code ownerColumn} are written by the store that owns the table, never
 * taken from a request. A resource without an owner column passes {@code null}; SELF then contributes
 * nothing, which is the SQL side of {@code ResourceType.supportsSelf} refusing to configure it.
 *
 * <p>The id set is sorted so the same scope always produces the same statement; the ids themselves are
 * bound, never spliced into the text.
 */
public record ScopeSql(String sql, List<Object> args) {

    public ScopeSql {
        args = List.copyOf(args);
    }

    public static ScopeSql tenantWide() {
        return new ScopeSql("1 = 1", List.of());
    }

    public static ScopeSql none() {
        return new ScopeSql("1 = 0", List.of());
    }

    public static ScopeSql of(ResolvedScope scope, String callerId, String idColumn, String ownerColumn) {
        if (scope.tenantWide()) {
            return tenantWide();
        }
        List<String> alternatives = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        if (scope.self() && ownerColumn != null && callerId != null) {
            alternatives.add(ownerColumn + " = ?");
            args.add(callerId);
        }
        if (!scope.ids().isEmpty()) {
            if (idColumn == null) {
                throw new IllegalArgumentException("a CUSTOM scope needs an id column");
            }
            TreeSet<UUID> ids = new TreeSet<>(scope.ids());
            alternatives.add(idColumn + " IN (" + String.join(", ", Collections.nCopies(ids.size(), "?")) + ")");
            for (UUID id : ids) {
                args.add(id.toString());
            }
        }
        if (alternatives.isEmpty()) {
            return none();
        }
        return new ScopeSql("(" + String.join(" OR ", alternatives) + ")", args);
    }
}
