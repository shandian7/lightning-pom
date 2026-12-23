package com.lightningpom.pipeline.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reading a configuration's recent release batches, for the service that alerts about failed ones.
 *
 * <p>The batch is the aggregate this service writes; the alert only needs to name a failure, so the whole record
 * crosses as it stands rather than being flattened into a second shape that could drift from it.
 */
@RestController
@RequestMapping("/internal/build-releases")
public class BuildReleaseInternalController {

    private final BuildReleaseStore releases;

    public BuildReleaseInternalController(BuildReleaseStore releases) {
        this.releases = releases;
    }

    @PostMapping("/recent-for-config")
    public List<BuildReleaseBatch> recentForConfig(@RequestBody ConfigRef request) {
        return releases.recentForConfig(
                TenantId.parse(request.tenant()), UUID.fromString(request.configId()), request.limit());
    }

    public record ConfigRef(String tenant, String configId, int limit) {}
}
