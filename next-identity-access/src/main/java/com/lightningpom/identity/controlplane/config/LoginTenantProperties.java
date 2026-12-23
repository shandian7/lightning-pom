package com.lightningpom.identity.controlplane.config;

import com.lightningpom.core.TenantId;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The tenants an anonymous sign-in card may offer. This is deployment metadata, not an account's memberships:
 * the authenticated {@code /tenants} endpoint remains the only source of "my tenants".
 */
@ConfigurationProperties(prefix = "lightningpom.login")
public record LoginTenantProperties(List<Option> tenants) {

    public LoginTenantProperties {
        tenants = tenants == null ? List.of() : List.copyOf(tenants);
        long distinct = tenants.stream().map(Option::tenant).distinct().count();
        if (distinct != tenants.size()) {
            throw new IllegalArgumentException("lightningpom.login.tenants contains duplicate tenant ids");
        }
    }

    /** A configured id and the name the sign-in selector shows for it. */
    public record Option(String tenant, String displayName) {
        public Option {
            TenantId.parse(tenant);
            if (displayName == null || displayName.isBlank()) {
                throw new IllegalArgumentException("lightningpom.login.tenants display-name is required");
            }
        }
    }
}
