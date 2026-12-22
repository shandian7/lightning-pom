package com.lightningpom.identity.controlplane.config;

import com.lightningpom.identity.core.usecase.RbacBootstrap;
import java.time.Clock;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * Fills the tenant role copies after Flyway has created V60 and before the first request is served.
 *
 * <p>Failing startup is deliberate: an upgraded database with no tenant roles would let people sign in and
 * then answer empty permissions, which looks like a product bug rather than an incomplete migration.
 */
public final class RbacBootstrapRunner implements ApplicationRunner {

    private static final System.Logger LOG = System.getLogger(RbacBootstrapRunner.class.getName());

    private final RbacBootstrap bootstrap;
    private final Clock clock;

    public RbacBootstrapRunner(RbacBootstrap bootstrap, Clock clock) {
        this.bootstrap = bootstrap;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        bootstrap.run(clock.instant());
        LOG.log(System.Logger.Level.INFO, "rbac bootstrap completed");
    }
}
