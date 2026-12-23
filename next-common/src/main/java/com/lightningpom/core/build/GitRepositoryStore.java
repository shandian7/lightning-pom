package com.lightningpom.core.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The tenant-scoped repository rows. There is no update: a changed credential is a delete and a create. */
public interface GitRepositoryStore {

    List<GitRepository> list(TenantId tenant);

    /**
     * One page of repositories for a caller's row scope (D2). SELF means the rows the caller created
     * ({@code created_by}); CUSTOM ids are repository ids. The default slices {@link #list}.
     */
    default PageResult<GitRepository> page(TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
        List<GitRepository> visible = list(tenant).stream()
                .filter(repository -> scope.allows(repository.id(), repository.createdBy(), callerId))
                .toList();
        int from = (int) Math.min(request.offset(), visible.size());
        int to = Math.min(from + request.size(), visible.size());
        return PageResult.of(visible.subList(from, to), visible.size(), request);
    }

    Optional<GitRepository> find(TenantId tenant, UUID id);

    /** The row a build configuration names by url, or empty when the tenant has not recorded one. */
    Optional<GitRepository> findByUrl(TenantId tenant, String url);

    void create(GitRepository repository);

    boolean delete(TenantId tenant, UUID id);
}
