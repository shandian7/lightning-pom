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
