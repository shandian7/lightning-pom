package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.config.LoginTenantProperties;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public, deliberately small tenant list used before credentials are proved. It exposes only configured ids
 * and display names; it never answers which tenants an account belongs to.
 */
@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
public class LoginTenantController {

    private final LoginTenantProperties configured;
    private final TenantStore tenants;

    public LoginTenantController(LoginTenantProperties configured, TenantStore tenants) {
        this.configured = configured;
        this.tenants = tenants;
    }

    @GetMapping("/login/tenants")
    public LoginTenantsView list() {
        List<LoginTenantView> active = configured.tenants().stream()
                .map(option -> new LoginTenantView(option.tenant(), option.displayName()))
                .filter(option -> tenants.statusOf(TenantId.parse(option.tenant())) == TenantStatus.ACTIVE)
                .toList();
        return new LoginTenantsView(active);
    }

    public record LoginTenantView(String tenant, String displayName) {}

    public record LoginTenantsView(List<LoginTenantView> tenants) {}
}
