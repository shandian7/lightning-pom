package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Binds the minimum effective actions for one run without granting a broad internal OWNER role. */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineExecutionIdentity {

    private static final Set<Action> ACTIONS =
            Set.of(Action.MANAGE_BUILDS, Action.DISPATCH_COMMAND, Action.READ_SCRIPTS, Action.READ_ALERTS);

    public Principal principal(PipelineRun run) {
        return new Principal(run.triggeredBy(), TenantId.parse(run.tenantId().toString()), Set.of(Role.OPERATOR));
    }

    public <T> T run(PipelineRun pipelineRun, Supplier<T> work) {
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : Set.of(
                ResourceType.BUILD_CONFIG, ResourceType.GIT_REPOSITORY, ResourceType.SCRIPT, ResourceType.AGENT)) {
            scopes.put(type, ResolvedScope.all());
        }
        PermissionSnapshot snapshot = new PermissionSnapshot(ACTIONS, Set.of(), Set.of(), scopes, false, List.of());
        return PermissionContext.callWith(snapshot, work);
    }

    public void run(PipelineRun pipelineRun, Runnable work) {
        run(pipelineRun, () -> {
            work.run();
            return null;
        });
    }
}
