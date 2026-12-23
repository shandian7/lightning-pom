package com.lightningpom.identity.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** Closes terminal sockets held by the asset-operations service; identity owns the trigger, not the sockets. */
public final class RemoteTerminalSessionCloser implements TerminalSessionCloser {

    private final RestClient http;
    private final String baseUrl;

    public RemoteTerminalSessionCloser(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public void closeAll(TenantId tenant, UUID assetId, String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", tenant.value().toString());
        body.put("assetId", assetId.toString());
        body.put("reason", reason);
        http.post()
                .uri("/internal/terminal-session-closer/close-asset")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public void closeTenant(TenantId tenant, String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tenantId", tenant.value().toString());
        body.put("reason", reason);
        http.post()
                .uri("/internal/terminal-session-closer/close-tenant")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public String toString() {
        return "RemoteTerminalSessionCloser[" + baseUrl + "]";
    }
}
