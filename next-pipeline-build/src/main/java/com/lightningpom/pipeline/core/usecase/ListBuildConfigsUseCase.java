package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.util.List;

/** Lists the tenant's build configurations; the build screen's own read. */
public final class ListBuildConfigsUseCase {

    public static final Action ACTION = Action.READ_BUILDS;

    private final BuildConfigStore configs;

    public ListBuildConfigsUseCase(BuildConfigStore configs) {
        this.configs = configs;
    }

    public List<BuildConfig> list(Principal caller, TenantId tenant) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, ACTION, ResourceType.BUILD_CONFIG, tenant);
        return configs.list(tenant).stream()
                .filter(config -> scope.allows(config.id(), config.createdBy(), caller.id()))
                .toList();
    }

    /** One page, with SELF resolved to the configurations the caller created. */
    public PageResult<BuildConfig> page(Principal caller, TenantId tenant, String query, PageRequest request) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, ACTION, ResourceType.BUILD_CONFIG, tenant);
        String needle = query == null || query.isBlank() ? null : query.trim();
        return configs.page(tenant, scope, caller.id(), needle, request);
    }
}
