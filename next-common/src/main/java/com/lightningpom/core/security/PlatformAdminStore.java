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
package com.lightningpom.core.security;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The platform administrator list; deliberately separate from tenant roles. */
public interface PlatformAdminStore {

    boolean exists(UUID userId);

    List<UUID> list();

    void grant(UUID userId, String actor, Instant now);

    /** Atomically refuses to remove the last administrator. */
    void revokeUnlessLast(UUID userId);

    /** The platform-admin flag is part of the permission snapshot; changing it bumps the pair's version. */
    default void bumpPermissionVersion(UUID userId) {
        // no storage for the version here
    }
}
