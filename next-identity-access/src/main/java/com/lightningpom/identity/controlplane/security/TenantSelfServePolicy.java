package com.lightningpom.identity.controlplane.security;

import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.controlplane.config.TenantSelfServeProperties;

/**
 * The one decision point for self-service tenant creation: is the switch on, and is the deployment under its
 * ceiling. Both answers travel to the rail so the "create" entry can be dimmed before a click instead of being
 * refused after a name was typed - and {@link #assertAllowed} remains the gate the server actually enforces,
 * so a hand-crafted POST cannot skip the front door's knowledge.
 *
 * <p>Only the self-service route ({@code POST /api/v1/tenants}) consults this. The platform channel keeps no
 * ceiling: recovery after a limit was hit must not be blocked by the limit.
 */
public final class TenantSelfServePolicy {

    private final TenantSelfServeProperties properties;
    private final TenantStore tenants;

    public TenantSelfServePolicy(TenantSelfServeProperties properties, TenantStore tenants) {
        this.properties = properties;
        this.tenants = tenants;
    }

    /** The state the switcher renders: disabled, or enabled with the headroom left under the ceiling. */
    public SelfServeView view(Principal caller) {
        long count = tenants.listAll().size();
        return new SelfServeView(
                properties.enabled(),
                properties.maxCount(),
                (int) Math.min(count, Integer.MAX_VALUE),
                !properties.enabled() || properties.reachedCeiling(count));
    }

    /** Throws when the caller may not found a tenant through the self-service door. */
    public void assertAllowed(Principal caller) {
        long count = tenants.listAll().size();
        if (!properties.enabled()) {
            throw new AuthorizationException("self-service tenant creation is switched off on this deployment");
        }
        if (properties.reachedCeiling(count)) {
            throw new AuthorizationException(
                    "this deployment already holds " + count + " tenants and the ceiling is " + properties.maxCount());
        }
    }

    /** What the rail asks for before offering the create dialog. */
    public record SelfServeView(boolean enabled, long maxCount, int tenantCount, boolean blocked) {}
}
