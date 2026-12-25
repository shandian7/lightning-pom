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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The one place a page becomes SQL.
 *
 * <p>Every paged read is two statements over the same predicate: an exact {@code COUNT(*)} and a
 * {@code LIMIT ? OFFSET ?} page. They are executed next to each other rather than inside a transaction
 * on purpose - a row inserted between them changes the total by one, which is the same window every
 * console with server-side paging has. The alternative, counting the page in memory, would report
 * {@code records.size()} as the total and put the old unbounded read back behind a smaller page.
 *
 * <p>The page arguments are appended after the caller's own, in the order the SQL writes them, so a
 * store passes one list and cannot drift the two statements apart.
 */
public final class PagedQuery {

    private PagedQuery() {}

    /** The table, columns and optional owner column one scoped name search reads. */
    public record ScopedTable(String name, String columns, String ownerColumn) {}

    /** The caller's scope, optional name filter and page request for a store's scoped list. */
    public record ScopedSearch(
            TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {}

    /** The scoped, name-filtered page shape shared by the registry stores. */
    public static <T> PageResult<T> fetchByName(
            JdbcTemplate jdbc, ScopedTable table, ScopedSearch search, RowMapper<T> mapper) {
        ScopeSql scoped = ScopeSql.of(search.scope(), search.callerId(), "id", table.ownerColumn());
        String predicate = " FROM " + table.name() + " WHERE tenant_id = ? AND " + scoped.sql();
        List<Object> args = new ArrayList<>();
        args.add(search.tenant().toString());
        args.addAll(scoped.args());
        if (search.query() != null && !search.query().isBlank()) {
            predicate += " AND name LIKE ?";
            args.add("%" + search.query().trim() + "%");
        }
        return fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT " + table.columns() + predicate + " ORDER BY name LIMIT ? OFFSET ?",
                mapper,
                search.request(),
                args);
    }

    public static <T> PageResult<T> fetch(
            JdbcTemplate jdbc,
            String countSql,
            String pageSql,
            RowMapper<T> mapper,
            PageRequest request,
            List<Object> args) {
        Integer total = jdbc.queryForObject(countSql, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(request.size());
        pageArgs.add(request.offset());
        List<T> records = jdbc.query(pageSql, mapper, pageArgs.toArray());
        return PageResult.of(records, total == null ? 0 : total, request);
    }
}
