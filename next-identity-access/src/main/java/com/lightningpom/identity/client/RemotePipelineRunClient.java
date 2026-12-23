package com.lightningpom.identity.client;

import java.util.Optional;
import java.util.UUID;
import org.springframework.web.client.RestClient;

/**
 * The pipeline-build service, reached over HTTP, for the pipeline runs.
 */
public final class RemotePipelineRunClient implements PipelineRunClient {

    /** The tenant the call stands in. */
    public static final String TENANT_HEADER = "X-LightningPom-Tenant";

    private final RestClient http;
    private final String baseUrl;

    public RemotePipelineRunClient(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Optional<PipelineRunSummary> findRun(UUID tenantId, UUID runId) {
        return Optional.ofNullable(http.get()
                .uri("/api/v1/pipeline-runs/" + runId)
                .header(TENANT_HEADER, tenantId.toString())
                .retrieve()
                .body(PipelineRunSummary.class));
    }

    @Override
    public String toString() {
        return "RemotePipelineRunClient[" + baseUrl + "]";
    }
}
