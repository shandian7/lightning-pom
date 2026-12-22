package com.lightningpom.pipeline.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** The tenant's variables with secrets opened, reached over system-config's internal door. */
public final class RemoteTenantVariableResolver implements TenantVariableResolver {

    private final RestClient http;

    public RemoteTenantVariableResolver(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Map<String, String> values(TenantId tenant) {
        Map<String, String> answer = RemoteCall.call(
                "system-config",
                "TenantVariableResolver.values",
                () -> http.post()
                        .uri("/internal/tenant-variable/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new TenantRef(tenant.toString()))
                        .retrieve()
                        .body(new ParameterizedTypeReference<Map<String, String>>() {}));
        return answer == null ? Map.of() : answer;
    }

    public record TenantRef(String tenant) {}
}
