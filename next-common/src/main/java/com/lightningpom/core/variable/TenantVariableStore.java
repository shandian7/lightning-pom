package com.lightningpom.core.variable;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.util.List;
import java.util.Optional;

/**
 * The tenant-wide variable set.
 *
 * <p>{@link #listAll} exists beside {@link #page} because the run path needs every value at once, while the
 * console needs one page and no values at all. Keeping them apart is what stops the run path from paginating
 * (a missing page would silently run with a subset) and stops the console from reading secrets it must not show.
 */
public interface TenantVariableStore {

    PageResult<TenantVariable> page(TenantId tenant, PageRequest request);

    /** Every row, for the merge a run performs. Ordered by name so two runs render identically. */
    List<TenantVariable> listAll(TenantId tenant);

    Optional<TenantVariable> find(TenantId tenant, String key);

    /** Inserts or replaces one name; the row's {@code createdAt} is kept across a replace. */
    void save(TenantVariable variable);

    boolean delete(TenantId tenant, String key);
}
