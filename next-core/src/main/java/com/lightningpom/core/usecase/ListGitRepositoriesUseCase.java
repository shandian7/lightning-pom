package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.List;

/**
 * Lists the tenant's git repositories. A read: the rows come back with their sealed column untouched, and
 * the answer is what the console's build screen shows as the pick-list a build configuration names.
 */
public final class ListGitRepositoriesUseCase {

    public static final Action ACTION = Action.READ_BUILDS;

    private final GitRepositoryStore repositories;

    public ListGitRepositoriesUseCase(GitRepositoryStore repositories) {
        this.repositories = repositories;
    }

    public List<GitRepository> list(Principal caller, TenantId tenant) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, ACTION, ResourceType.GIT_REPOSITORY, tenant);
        return repositories.list(tenant).stream()
                .filter(repository -> scope.allows(repository.id(), repository.createdBy(), caller.id()))
                .toList();
    }

    /** One page, with SELF resolved to the repositories the caller added. */
    public PageResult<GitRepository> page(Principal caller, TenantId tenant, PageRequest request) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, ACTION, ResourceType.GIT_REPOSITORY, tenant);
        return repositories.page(tenant, scope, caller.id(), request);
    }
}
