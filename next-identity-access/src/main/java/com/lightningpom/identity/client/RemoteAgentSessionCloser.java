package com.lightningpom.identity.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.AgentSessionCloser;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * Ends a suspended tenant's live agent sessions, which are held by the access-gateway service.
 *
 * <p>Identity owns the account and the status; the sockets live in the gateway, so suspending a tenant
 * crosses there through its internal door.
 */
public final class RemoteAgentSessionCloser implements AgentSessionCloser {

    private final RestClient http;
    private final String baseUrl;

    public RemoteAgentSessionCloser(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public void closeTenant(TenantId tenant, String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", tenant.value().toString());
        body.put("reason", reason);
        http.post()
                .uri("/internal/agent-session-closer/close-tenant")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public String toString() {
        return "RemoteAgentSessionCloser[" + baseUrl + "]";
    }
}
