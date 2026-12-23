package com.lightningpom.asset.core.script;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.script.ScriptRun;
import java.util.List;
import java.util.UUID;

/**
 * The tenant-scoped, append-only execution history of the script library.
 *
 * <p>There is deliberately no update and no delete: a run happened or it did not, and a history an
 * operator can rewrite is not evidence. The row is written in the same unit of work as its chain event,
 * so a reader of either sees the same run.
 */
public interface ScriptRunStore {

    void record(ScriptRun run);

    /**
     * Newest first. The script is part of the key because the only read today is one script's history;
     * the tenant is required for the same reason every other store requires it.
     */
    List<ScriptRun> list(TenantId tenant, UUID scriptId, int limit);

    /** The fallback window for adapters without a database (D2); the JDBC adapter never reads this many. */
    int PAGE_FALLBACK_LIMIT = 1000;

    /** One page of a script's history (D2); the parent script's row scope is checked by the use case. */
    default PageResult<ScriptRun> page(TenantId tenant, UUID scriptId, PageRequest request) {
        List<ScriptRun> all = list(tenant, scriptId, PAGE_FALLBACK_LIMIT);
        int from = (int) Math.min(request.offset(), all.size());
        int to = Math.min(from + request.size(), all.size());
        return PageResult.of(all.subList(from, to), all.size(), request);
    }
}
