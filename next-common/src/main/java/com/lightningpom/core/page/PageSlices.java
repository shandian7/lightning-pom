package com.lightningpom.core.page;

import java.util.List;
import java.util.function.Predicate;

/**
 * One in-memory page, for adapters that do not have a database to page in.
 *
 * <p>This is the single Java-side definition of "a page": the JDBC adapters hand the same question to
 * {@code COUNT(*)} and {@code LIMIT/OFFSET}, and a test double that keeps its rows in a list comes here
 * rather than growing a second copy of the offset arithmetic. The predicate is the row scope, applied
 * before the window so the total counts only rows the caller may see - the same order the SQL takes.
 */
public final class PageSlices {

    private PageSlices() {}

    public static <T> PageResult<T> of(List<T> rows, Predicate<T> visible, PageRequest request) {
        List<T> kept = rows.stream().filter(visible).toList();
        int from = (int) Math.min(request.offset(), kept.size());
        int to = Math.min(from + request.size(), kept.size());
        return PageResult.of(kept.subList(from, to), kept.size(), request);
    }
}
