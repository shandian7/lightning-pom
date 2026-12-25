/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.identity.controlplane.security;

import com.lightningpom.core.TenantId;
import com.lightningpom.identity.core.identity.AccountPolicy;
import com.lightningpom.identity.core.identity.BootstrapAdminAccount;
import java.time.Clock;
import java.util.Arrays;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.env.Environment;

/**
 * Runs {@link BootstrapAdminAccount} once at startup from operator-supplied configuration.
 *
 * <p>{@code SmartInitializingSingleton} rather than {@code ApplicationRunner}: the web server starts
 * during {@code finishRefresh}, which is after singletons are instantiated, so a runner would leave a
 * window where the port answers before anyone can sign in.
 *
 * <p>No branch here logs the password. It arrives as a {@code String} from the environment, which
 * means it is an immutable heap copy we cannot wipe — that is the cost of using configuration as the
 * delivery channel, and the reason the recommendation after a successful bootstrap is to drop the
 * property again.
 */
public final class BootstrapAdminRunner implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminRunner.class);

    private static final String LOGIN_PROPERTY = "lightningpom.security.bootstrap-admin-login";
    private static final String PASSWORD_PROPERTY = "lightningpom.security.bootstrap-admin-password";
    private static final String TENANT_PROPERTY = "lightningpom.security.bootstrap-admin-tenant";
    private static final String REQUIRE_PASSWORD_CHANGE_PROPERTY =
            "lightningpom.security.bootstrap-admin-require-password-change";

    private final BootstrapAdminAccount bootstrap;
    private final Environment environment;
    private final Clock clock;

    public BootstrapAdminRunner(BootstrapAdminAccount bootstrap, Environment environment, Clock clock) {
        this.bootstrap = bootstrap;
        this.environment = environment;
        this.clock = clock;
    }

    @Override
    public void afterSingletonsInstantiated() {
        String login = environment.getProperty(LOGIN_PROPERTY, "admin");
        String password = environment.getProperty(PASSWORD_PROPERTY);
        if (password == null || password.isBlank()) {
            log.info(
                    "No local account is configured; set {} to create the first operator login '{}'.",
                    PASSWORD_PROPERTY,
                    login);
            return;
        }

        TenantId tenant = tenant();
        boolean requirePasswordChange = environment.getProperty(REQUIRE_PASSWORD_CHANGE_PROPERTY, Boolean.class, false);
        char[] secret = password.toCharArray();
        try {
            BootstrapAdminAccount.Outcome outcome =
                    bootstrap.run(login, secret, tenant, clock.instant(), requirePasswordChange);
            switch (outcome) {
                case CREATED ->
                    log.info(
                            "Bootstrapped local operator '{}' in tenant {}; remove {} now that the account exists.",
                            login,
                            tenant,
                            PASSWORD_PROPERTY);
                case SKIPPED_ACCOUNTS_EXIST -> log.debug("Bootstrap skipped: accounts already exist.");
                // Warn rather than debug, and named: two instances sharing a database both configured to
                // bootstrap the same login get one account, and the node that lost does NOT have the password
                // it was given. The deployment notes tell an operator to unset this variable afterwards; without
                // this line they would sign in with the other node's secret and have nothing telling them the
                // two differ.
                case SKIPPED_ACCOUNT_NAME_TAKEN ->
                    log.warn(
                            "Local operator '{}' was created by another instance first;"
                                    + " the password configured on this node was not applied. Remove {} here.",
                            login,
                            PASSWORD_PROPERTY);
                case REJECTED_PASSWORD_TOO_SHORT ->
                    log.error(
                            "Bootstrap refused: password must be at least {} characters. " + "No account was created.",
                            AccountPolicy.MIN_PASSWORD_LENGTH);
                case REJECTED_INVALID_LOGIN_NAME ->
                    log.error("Bootstrap refused: '{}' is not a valid login name. " + "No account was created.", login);
            }
        } finally {
            Arrays.fill(secret, (char) 0);
        }
    }

    private TenantId tenant() {
        String configured = environment.getProperty(TENANT_PROPERTY);
        if (configured == null || configured.isBlank()) {
            return TenantId.STANDALONE;
        }
        return new TenantId(UUID.fromString(configured));
    }
}
