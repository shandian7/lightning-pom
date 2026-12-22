package com.lightningpom.ai.client;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.observation.MetricStep;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The observability service, reached over its internal door for the MCP tool that reads an agent's metric
 * history.
 *
 * <p>The caller's identity travels in headers, because the owning service is the one that authorizes the read.
 */
public final class RemoteMcpMetricsClient implements McpMetricsClient {

    /** The tenant the call stands in. */
    public static final String TENANT_HEADER = "X-LightningPom-Tenant";

    /** The account the call stands for. */
    public static final String USER_HEADER = "X-LightningPom-User";

    /** The roles that account holds, comma separated. */
    public static final String ROLES_HEADER = "X-LightningPom-Roles";

    private static final String BASE = "/internal/mcp-metrics-client";

    private final RestClient http;
    private final String baseUrl;

    public RemoteMcpMetricsClient(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = baseUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Map<String, Object> readHistory(
            Principal caller,
            TenantId tenant,
            AgentId agentId,
            Instant from,
            Instant to,
            MetricStep step,
            Instant now) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("agentId", agentId.toString());
        body.put("from", from.toString());
        body.put("to", to.toString());
        body.put("step", step.name().toLowerCase(java.util.Locale.ROOT));
        body.put("now", now == null ? null : now.toString());
        Map<String, Object> answer = http.post()
                .uri(BASE + "/read-history")
                .contentType(MediaType.APPLICATION_JSON)
                .headers(headers -> identify(headers, caller, tenant))
                .body(body)
                .retrieve()
                .body(new ParameterizedTypeReference<Map<String, Object>>() {});
        return answer == null ? Map.of() : answer;
    }

    private static void identify(HttpHeaders headers, Principal caller, TenantId tenant) {
        headers.set(TENANT_HEADER, tenant.value().toString());
        headers.set(USER_HEADER, caller.id());
        headers.set(
                ROLES_HEADER, caller.roles().stream().map(Enum::name).sorted().collect(Collectors.joining(",")));
    }

    @Override
    public String toString() {
        return "RemoteMcpMetricsClient[" + baseUrl + "]";
    }
}
