package com.lightningpom.identity.controlplane.config;

import com.lightningpom.core.security.PlatformAdminStore;
import java.time.Clock;
import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/** Grants the account named by lightningpom.platform-admin-user, if the deployment set one. */
public final class PlatformAdminBootstrapRunner implements ApplicationRunner {

    private static final System.Logger LOG = System.getLogger(PlatformAdminBootstrapRunner.class.getName());

    private final PlatformAdminStore admins;
    private final String userId;
    private final Clock clock;

    public PlatformAdminBootstrapRunner(PlatformAdminStore admins, String userId, Clock clock) {
        this.admins = admins;
        this.userId = userId;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        UUID id = UUID.fromString(userId);
        if (!admins.exists(id)) {
            admins.grant(id, "bootstrap", clock.instant());
            LOG.log(System.Logger.Level.INFO, "platform administrator granted from deployment configuration");
        }
    }
}
