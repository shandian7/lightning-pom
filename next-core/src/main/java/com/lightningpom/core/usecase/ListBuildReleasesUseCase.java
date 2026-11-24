package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildConfig;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseSnapshot;
import com.lightningpom.core.build.BuildReleaseStore;
import com.lightningpom.core.build.BuildRunNotFoundException;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The release history of one run, or of one configuration across runs.
 *
 * <p>Both lists answer with snapshots rather than bare batches because every action the console offers on a
 * history row - retry the failed machines, copy this release, roll back to the previous successful one - needs
 * the target list as well as the aggregate. The limit is bounded here so a caller cannot ask for the whole
 * history in one response.
 */
public final class ListBuildReleasesUseCase {

    private static final int DEFAULT_LIMIT = 20;

    private static final int MAX_LIMIT = 100;

    private final BuildConfigStore configs;
    private final BuildRunStore runs;
    private final BuildReleaseStore releases;

    public ListBuildReleasesUseCase(BuildConfigStore configs, BuildRunStore runs, BuildReleaseStore releases) {
        this.configs = configs;
        this.runs = runs;
        this.releases = releases;
    }

    public List<BuildReleaseSnapshot> listForRun(
            Principal caller, TenantId tenant, UUID configId, UUID runId, int limit) {
        requireConfig(caller, tenant, configId);
        requireRunOfConfig(tenant, configId, runId);
        return snapshots(tenant, releases.recentForRun(tenant, runId, bounded(limit)));
    }

    public List<BuildReleaseSnapshot> listForConfig(Principal caller, TenantId tenant, UUID configId, int limit) {
        requireConfig(caller, tenant, configId);
        return snapshots(tenant, releases.recentForConfig(tenant, configId, bounded(limit)));
    }

    /** One page of a run's release history (D2); the configuration's scope gates the whole page. */
    public PageResult<BuildReleaseSnapshot> pageForRun(
            Principal caller, TenantId tenant, UUID configId, UUID runId, PageRequest request) {
        requireConfig(caller, tenant, configId);
        requireRunOfConfig(tenant, configId, runId);
        return snapshotsPage(tenant, releases.pageRecentForRun(tenant, runId, request));
    }

    /** One page of a configuration's release history across runs (D2). */
    public PageResult<BuildReleaseSnapshot> pageForConfig(
            Principal caller, TenantId tenant, UUID configId, PageRequest request) {
        requireConfig(caller, tenant, configId);
        return snapshotsPage(tenant, releases.pageRecentForConfig(tenant, configId, request));
    }

    /** The tenant gate, the row scope and the configuration's existence, in the order the read needs them. */
    private BuildConfig requireConfig(Principal caller, TenantId tenant, UUID configId) {
        RoleBasedAuthorizer.require(caller, Action.READ_BUILDS, tenant);
        BuildConfig config = configs.find(tenant, configId)
                .orElseThrow(() ->
                        new BuildConfigNotFoundException("no build configuration " + configId + " in this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, Action.READ_BUILDS, ResourceType.BUILD_CONFIG, tenant, config.id(), config.createdBy());
        return config;
    }

    private void requireRunOfConfig(TenantId tenant, UUID configId, UUID runId) {
        runs.find(tenant, runId)
                .filter(run -> run.configId().equals(configId))
                .orElseThrow(() -> new BuildRunNotFoundException(
                        "no run " + runId + " of configuration " + configId + " in this tenant"));
    }

    private PageResult<BuildReleaseSnapshot> snapshotsPage(TenantId tenant, PageResult<BuildReleaseBatch> page) {
        return page.map(batch -> new BuildReleaseSnapshot(batch, releases.targets(tenant, batch.id())));
    }

    private List<BuildReleaseSnapshot> snapshots(TenantId tenant, List<BuildReleaseBatch> batches) {
        List<BuildReleaseSnapshot> out = new ArrayList<>(batches.size());
        for (BuildReleaseBatch batch : batches) {
            out.add(new BuildReleaseSnapshot(batch, releases.targets(tenant, batch.id())));
        }
        return List.copyOf(out);
    }

    private static int bounded(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }
}
