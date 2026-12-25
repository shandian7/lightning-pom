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
package com.lightningpom.pipeline.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The caller an internal door acts as.
 *
 * <p>The internal routes are the service-to-service door: the calling service names the tenant and the
 * account it stands for, and the owning service is the one that decides. An account's session does not
 * travel between services, so the door binds the tenant's owner rights for the named account rather than
 * pretending to carry that account's own permission rows across the boundary. The account's id still
 * travels, because the audit trail has to name who asked.
 *
 * <p>The platform's own actions are not part of that grant: installation-wide administration stays with
 * the installation, not with a service that happens to be inside the cluster's network.
 */
final class InternalCaller {

    private InternalCaller() {}

    /** The principal the door acts as: the named account, with the tenant's owner rights. */
    static Principal principal(String callerId, TenantId tenant) {
        if (callerId == null || callerId.isBlank()) {
            throw new IllegalArgumentException("callerId is required");
        }
        Uuids.user(callerId);
        return new Principal(callerId, tenant, Set.of(Role.OWNER));
    }

    /** Runs the work with the owner rights bound for the duration of the call. */
    static <T> T call(Supplier<T> work) {
        return PermissionContext.callWith(snapshot(), work);
    }

    /** The tenant the request stands in. */
    static TenantId tenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        return new TenantId(Uuids.tenant(tenantId));
    }

    /** The tenant the request stands in, as the id the stores take. */
    static UUID tenantId(String tenantId) {
        return tenant(tenantId).value();
    }

    /** The instant the request names; a request that names none is answered with the clock's now. */
    static Instant instant(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("now is required");
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException malformed) {
            throw new IllegalArgumentException("now must be an ISO-8601 instant, got '" + value + "'");
        }
    }

    /** One id the request names. */
    static UUID id(String value, String what) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(what + " is required");
        }
        return Uuids.repository(value);
    }

    /** The rights the door binds: the tenant's actions over the tenant's rows. */
    private static PermissionSnapshot snapshot() {
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        return new PermissionSnapshot(EnumSet.allOf(Action.class), Set.of(), Set.of(), scopes, false, List.of());
    }
}
