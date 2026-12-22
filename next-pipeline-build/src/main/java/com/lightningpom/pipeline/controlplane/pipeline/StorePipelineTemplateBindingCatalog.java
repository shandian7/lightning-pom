package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.pipeline.client.ScriptStore;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateBindingCatalog;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortability.ResourceType;
import java.util.UUID;

/** The store-backed answer to "does this tenant own a live resource of that kind". */
public final class StorePipelineTemplateBindingCatalog implements PipelineTemplateBindingCatalog {

    private final BuildConfigStore builds;
    private final ScriptStore scripts;
    private final AlertChannelStore channels;
    private final AgentStore agents;
    private final AssetStore assets;

    public StorePipelineTemplateBindingCatalog(
            BuildConfigStore builds,
            ScriptStore scripts,
            AlertChannelStore channels,
            AgentStore agents,
            AssetStore assets) {
        this.builds = builds;
        this.scripts = scripts;
        this.channels = channels;
        this.agents = agents;
        this.assets = assets;
    }

    @Override
    public boolean exists(TenantId tenant, ResourceType resourceType, UUID resourceId) {
        return switch (resourceType) {
            case BUILD_CONFIG -> builds.find(tenant, resourceId).isPresent();
            case SCRIPT -> scripts.find(tenant, resourceId).isPresent();
            case AGENT ->
                agents.findById(tenant, new AgentId(resourceId))
                        .filter(agent -> !agent.isRevoked())
                        .isPresent();
            case CHANNEL -> channels.find(tenant, resourceId).isPresent();
            case SECRET -> assets.find(tenant, resourceId).isPresent();
        };
    }
}
