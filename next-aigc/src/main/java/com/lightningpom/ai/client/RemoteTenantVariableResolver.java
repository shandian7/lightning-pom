package com.lightningpom.ai.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * The tenant's variables with their secrets opened, reached over system-config's internal door.
 *
 * <p>The AI catalogue and embedding paths resolve model endpoints and keys from the tenant's sealed
 * variables. Those rows belong to system-config, so this client asks the owning service over its internal
 * route rather than reading the shared table directly - a refusal names the peer and the operation, and a
 * transport failure is reported as "could not be reached" rather than silently answering no variables
 * (which would look like an unconfigured tenant rather than an outage).
 */
public final class RemoteTenantVariableResolver implements TenantVariableResolver {

    private final RestClient http;

    public RemoteTenantVariableResolver(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Map<String, String> values(TenantId tenant) {
        Map<String, String> answer;
        try {
            answer = http.post()
                    .uri("/internal/tenant-variable/resolve")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new TenantRef(tenant.toString()))
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, String>>() {});
        } catch (RestClientException failure) {
            throw refusal(failure);
        }
        return answer == null ? Map.of() : answer;
    }

    private IllegalStateException refusal(RestClientException failure) {
        if (failure instanceof RestClientResponseException response) {
            return new IllegalStateException(
                    "system-config refused TenantVariableResolver.values with "
                            + response.getStatusCode().value(),
                    failure);
        }
        return new IllegalStateException(
                "system-config could not be reached for TenantVariableResolver.values", failure);
    }

    /** The wire shape system-config's internal resolve endpoint reads. */
    public record TenantRef(String tenant) {}
}
