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
package com.lightningpom.platform.controlplane.config;

import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;

/**
 * Deployment warnings the delivered configuration cannot say out loud. Production MySQL is meant to run
 * with TLS, but the default JDBC URL is a local/dev shape
 * ({@code useSSL=false}) kept so existing intranet deployments do not break. A document is read once;
 * a startup warning is seen every boot, so an operator who forgot the TLS connection string is told at
 * the moment it matters. The warning never refuses startup: whether to require TLS is a deployment
 * decision, not a code defect.
 */
@Configuration(proxyBeanMethods = false)
public class DeploymentWarningsConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(DeploymentWarningsConfiguration.class);

    @Bean
    @Order(StartupPhases.WARNINGS)
    ApplicationRunner databaseTlsWarning(Environment environment) {
        return new DatabaseTlsWarning(environment);
    }

    static final class DatabaseTlsWarning implements ApplicationRunner {

        private final Environment environment;

        DatabaseTlsWarning(Environment environment) {
            this.environment = environment;
        }

        @Override
        public void run(ApplicationArguments args) {
            String url = environment.getProperty("spring.datasource.url", "");
            if (!url.startsWith("jdbc:mysql") || hasTls(url)) {
                return;
            }
            LOG.warn(
                    "the cluster database URL has no TLS ({}): production must supply LIGHTNINGPOM_DB with "
                            + "sslMode=VERIFY_IDENTITY (or the server's equivalent) and a trust store - see HANDOFF §9",
                    url);
        }

        private static boolean hasTls(String url) {
            String lower = url.toLowerCase(Locale.ROOT);
            // MySQL Connector/J spells these sslMode values with underscores: REQUIRED, VERIFY_CA,
            // VERIFY_IDENTITY. useSSL=true is the legacy switch that still enables TLS.
            return lower.contains("sslmode=required")
                    || lower.contains("sslmode=verify_ca")
                    || lower.contains("sslmode=verify_identity")
                    || lower.contains("usessl=true");
        }
    }
}
