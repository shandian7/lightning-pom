package com.lightningpom.identity.controlplane.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Self-service tenant creation, the door an OWNER of any tenant walks through from the rail's switcher.
 *
 * <p>The switch keeps today's behaviour when absent: self-service on, no count ceiling. The ceiling counts
 * every tenant in the deployment, so it is a deployment-size guard, not a per-person quota - a person who
 * already founded three tenants is not punished for having done it while the count was low.
 *
 * <p>The platform channel ({@code /api/v1/platform/tenants}) is deliberately not gated by either value: a
 * platform administrator is not a tenant owner asking for a favour, and an operator performing recovery must
 * be able to stand a tenant back up after the count was hit.
 */
@ConfigurationProperties(prefix = "lightningpom.tenants.self-serve")
public record TenantSelfServeProperties(boolean enabled, long maxCount) {

    public static final TenantSelfServeProperties DEFAULTS = new TenantSelfServeProperties(true, 0L);

    public TenantSelfServeProperties {
        if (maxCount < 0) {
            throw new IllegalArgumentException(
                    "lightningpom.tenants.self-serve.max-count must be zero (no ceiling) or positive");
        }
    }

    /** True when a ceiling is set and the deployment has reached it. */
    public boolean reachedCeiling(long tenantCount) {
        return maxCount > 0 && tenantCount >= maxCount;
    }
}
