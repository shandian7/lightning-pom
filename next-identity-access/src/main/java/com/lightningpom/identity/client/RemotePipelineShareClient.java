package com.lightningpom.identity.client;

import com.lightningpom.core.pipeline.PipelineTemplateShare;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** The pipeline-build service, reached over its internal door for the template shares. */
public final class RemotePipelineShareClient implements PipelineShareClient {

    private final RestClient http;
    private final String baseUrl;

    public RemotePipelineShareClient(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Optional<PipelineTemplateShare> findByPair(UUID tenantId, UUID templateId, UUID granteeTenantId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", tenantId.toString());
        body.put("templateId", templateId.toString());
        body.put("granteeTenantId", granteeTenantId.toString());
        return Optional.ofNullable(http.post()
                .uri("/internal/pipeline-share-client/find-by-pair")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(PipelineTemplateShare.class));
    }

    @Override
    public int countForTemplate(UUID tenantId, UUID templateId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", tenantId.toString());
        body.put("templateId", templateId.toString());
        Count answer = http.post()
                .uri("/internal/pipeline-share-client/count-for-template")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(Count.class);
        return answer == null ? 0 : answer.count();
    }

    @Override
    public PipelineTemplateShare create(PipelineTemplateShare share) {
        return http.post()
                .uri("/internal/pipeline-share-client/create")
                .contentType(MediaType.APPLICATION_JSON)
                .body(share)
                .retrieve()
                .body(PipelineTemplateShare.class);
    }

    public record Count(int count) {}

    @Override
    public String toString() {
        return "RemotePipelineShareClient[" + baseUrl + "]";
    }
}
