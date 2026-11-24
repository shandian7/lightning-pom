package com.lightningpom.infra.jdbc;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The one place a page becomes SQL (D2, 2026-11-15).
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
