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

/** One kind of row a data scope can restrict. The owner column is what SELF means for that kind. */
public enum ResourceType {
    AGENT,
    ASSET,
    SCRIPT,
    BUILD_CONFIG,
    BUILD_RUN,
    TRANSFER,
    AUDIT_EVENT,
    MEMBERSHIP,
    SESSION,
    INVITATION,
    DOCKER_REGISTRY,
    GIT_REPOSITORY,
    USER_IDENTITY,
    TENANT;

    /**
     * Whether CUSTOM ids of this type are checked against a tenant-scoped directory at role-write time.
     * History and ephemeral rows are deliberately excluded: an id that no longer exists is not a foreign id.
     */
    public boolean hasDirectory() {
        return switch (this) {
            case AGENT, ASSET, SCRIPT, BUILD_CONFIG, DOCKER_REGISTRY, GIT_REPOSITORY, MEMBERSHIP, USER_IDENTITY -> true;
            case BUILD_RUN, TRANSFER, AUDIT_EVENT, SESSION, INVITATION, TENANT -> false;
        };
    }

    /** BUILD_RUN is derived from BUILD_CONFIG; it has no independent SELF rule. */
    public boolean supportsSelf() {
        return switch (this) {
            case SCRIPT, BUILD_CONFIG, DOCKER_REGISTRY, GIT_REPOSITORY, SESSION, USER_IDENTITY, MEMBERSHIP -> true;
            case AGENT, ASSET, BUILD_RUN, TRANSFER, AUDIT_EVENT, INVITATION, TENANT -> false;
        };
    }
}
