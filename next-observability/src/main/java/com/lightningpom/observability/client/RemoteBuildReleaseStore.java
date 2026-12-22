package com.lightningpom.observability.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseBatch;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * The recent release batches of one configuration, read from the service that runs them.
 *
 * <p>An alert about a failed release needs to name the batch, not to own it: the rows stay in pipeline-build and the
 * aggregate crosses exactly as written, so the two can never disagree about what a batch was.
 */
@Component
public final class RemoteBuildReleaseStore implements BuildReleaseStore {

    private static final String SERVICE = "pipeline-build";

    private final RestClient http;

    public RemoteBuildReleaseStore(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.pipeline-build.url:http://pipeline-build:8080}") String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public List<BuildReleaseBatch> recentForConfig(TenantId tenant, UUID configId, int limit) {
        BuildReleaseBatch[] answer = http.post()
                .uri("/internal/build-releases/recent-for-config")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ConfigRef(tenant.value().toString(), configId.toString(), limit))
                .retrieve()
                .body(BuildReleaseBatch[].class);
        if (answer == null) {
            throw new IllegalStateException(SERVICE + " answered a release read with nothing");
        }
        return Arrays.asList(answer);
    }

    public record ConfigRef(String tenant, String configId, int limit) {}
}
