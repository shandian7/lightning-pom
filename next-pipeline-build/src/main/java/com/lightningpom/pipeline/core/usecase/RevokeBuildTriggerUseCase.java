package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildTriggerStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.time.Instant;
import java.util.UUID;

/**
 * Closes a bearer-token door (P2#17). Revocation is a timestamp on the row, not a delete: the row is evidence
 * that the door existed, and the run rows that came through it name it by id.
 */
public final class RevokeBuildTriggerUseCase {

    public static final Action ACTION = Action.MANAGE_BUILDS;

    private final BuildConfigStore configs;
    private final BuildTriggerStore triggers;

    public RevokeBuildTriggerUseCase(BuildConfigStore configs, BuildTriggerStore triggers) {
        this.configs = configs;
        this.triggers = triggers;
    }

    public void revoke(Principal caller, TenantId tenant, UUID configId, UUID triggerId, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        BuildConfig config = configs.find(tenant, configId)
                .orElseThrow(
                        () -> new BuildConfigNotFoundException("no build config " + configId + " for this tenant"));
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.BUILD_CONFIG, config.id(), config.createdBy());
        triggers.revoke(tenant, configId, triggerId, now);
    }
}
