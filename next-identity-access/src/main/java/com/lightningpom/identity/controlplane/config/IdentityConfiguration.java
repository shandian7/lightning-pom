package com.lightningpom.identity.controlplane.config;

import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.usecase.ListPlatformTenantsUseCase;
import com.lightningpom.platform.controlplane.config.StartupPhases;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;

@Configuration(proxyBeanMethods = false)
public class IdentityConfiguration {

    @Bean
    ListPlatformTenantsUseCase listPlatformTenantsUseCase(TenantStore tenants, PlatformAdminStore admins) {
        return new ListPlatformTenantsUseCase(tenants, admins);
    }

    @Bean
    @Order(StartupPhases.SEED_PLATFORM_ADMIN)
    ApplicationRunner platformAdminBootstrapRunner(
            PlatformAdminStore admins, @Value("${lightningpom.platform-admin-user:}") String userId, Clock clock) {
        return new PlatformAdminBootstrapRunner(admins, userId, clock);
    }
}
