package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildTrigger;
import com.lightningpom.core.build.BuildTriggerStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.util.List;
import java.util.UUID;

/** Lists the bearer-token doors of one build config, newest per name order (P2#17). */
public final class ListBuildTriggersUseCase {

    public static final Action ACTION = Action.MANAGE_BUILDS;

    private final BuildConfigStore configs;
    private final BuildTriggerStore triggers;

    public ListBuildTriggersUseCase(BuildConfigStore configs, BuildTriggerStore triggers) {
        this.configs = configs;
        this.triggers = triggers;
    }

    public List<BuildTrigger> list(Principal caller, TenantId tenant, UUID configId) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        BuildConfig config = configs.find(tenant, configId)
                .orElseThrow(
                        () -> new BuildConfigNotFoundException("no build config " + configId + " for this tenant"));
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.BUILD_CONFIG, config.id(), config.createdBy());
        return triggers.list(tenant, configId);
    }
}
