package com.lightningpom.pipeline.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The build configurations the observability service reads.
 *
 * <p>An alert about a failing build only needs to name the configuration the build belongs to, so that is
 * the whole of what crosses the boundary. The rows themselves stay here: this service owns them.
 */
@RestController
@RequestMapping("/internal/build-config-store")
public class BuildConfigStoreController {

    private final BuildConfigStore configs;

    public BuildConfigStoreController(BuildConfigStore configs) {
        this.configs = configs;
    }

    /** The tenant's build configurations. */
    @PostMapping("/list")
    public List<BuildConfigView> list(@RequestBody ListRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        return configs.list(tenant).stream().map(BuildConfigView::of).toList();
    }

    /** The read's request: the tenant the rows belong to. */
    public record ListRequest(String tenantId) {}

    /** One build configuration, as the reading service needs it: the id and nothing else. */
    public record BuildConfigView(UUID id) {

        static BuildConfigView of(BuildConfig config) {
            return new BuildConfigView(config.id());
        }
    }
}
