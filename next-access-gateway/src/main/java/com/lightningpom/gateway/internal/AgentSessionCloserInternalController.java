package com.lightningpom.gateway.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Closes every live agent command socket of a tenant when the identity service suspends it.
 *
 * <p>The sessions live in this service only; identity holds the account and the status, so the call
 * crosses here when a tenant is suspended. The request names the tenant and the reason written to the
 * closing frames.
 */
@RestController
@RequestMapping("/internal/agent-session-closer")
public class AgentSessionCloserInternalController {

    private final AgentSessionHandler sessions;

    public AgentSessionCloserInternalController(AgentSessionHandler sessions) {
        this.sessions = sessions;
    }

    @PostMapping("/close-tenant")
    public void closeTenant(@RequestBody CloseTenantRequest request) {
        TenantId tenant = TenantId.parse(request.tenantId());
        sessions.closeTenant(tenant, request.reason() == null ? "" : request.reason());
    }

    public record CloseTenantRequest(String tenantId, String reason) {}
}
