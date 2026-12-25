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
