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
package com.lightningpom.platform.controlplane.security;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RolePolicy;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpHeaders;

/**
 * The caller of a service-to-service call, and the authority the call runs under.
 *
 * <p>A service-to-service call has no session, so the calling service states who it stands for in headers
 * and this side turns that into a principal. The three header names are the wire contract shared with
 * {@code RemoteCall.identify}; they are declared here as literals rather than imported from a client
 * package so the owner of an internal route never depends on its caller's code.
 *
 * <p>The authority is bound from the roles the caller states, which is the platform's own grant table
 * applied to a forwarded identity. That is only as trustworthy as the network the call came over, which
 * is why these are internal routes and why the deployment must keep them off the public edge.
 */
public final class InternalCallers {

    /** The tenant the call stands in. */
    public static final String TENANT_HEADER = "X-LightningPom-Tenant";

    /** The account the call stands for. */
    public static final String USER_HEADER = "X-LightningPom-User";

    /** The roles that account holds, comma separated. */
    public static final String ROLES_HEADER = "X-LightningPom-Roles";

    private InternalCallers() {}

    /** The account the call stands for, read from the headers the calling service set. */
    public static Principal principal(HttpHeaders headers) {
        String tenant = headers.getFirst(TENANT_HEADER);
        String user = headers.getFirst(USER_HEADER);
        if (tenant == null || tenant.isBlank() || user == null || user.isBlank()) {
            throw new IllegalArgumentException("an internal call must carry the caller's tenant and account");
        }
        return new Principal(user, TenantId.parse(tenant), roles(headers));
    }

    /** The account of a call that may legitimately have no caller (an observer folding a frame). */
    public static Principal optionalPrincipal(HttpHeaders headers) {
        String tenant = headers.getFirst(TENANT_HEADER);
        String user = headers.getFirst(USER_HEADER);
        if (tenant == null || tenant.isBlank() || user == null || user.isBlank()) {
            return null;
        }
        return new Principal(user, TenantId.parse(tenant), roles(headers));
    }

    private static Set<Role> roles(HttpHeaders headers) {
        Set<Role> roles = new LinkedHashSet<>();
        String names = headers.getFirst(ROLES_HEADER);
        if (names == null || names.isBlank()) {
            return roles;
        }
        for (String name : names.split(",")) {
            if (!name.isBlank()) {
                roles.add(Role.parse(name.trim()));
            }
        }
        return roles;
    }

    /** Runs the work with the caller's own authority bound, and answers with what it produced. */
    public static <T> T authorized(Principal caller, Supplier<T> work) {
        return PermissionContext.callWith(RolePolicy.legacySnapshot(caller), work);
    }

    /** Reads an id the way every other id in the platform is read: one sentence, and no echo of the text. */
    public static UUID uuid(String text, String what) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException(what + " is required");
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException notAnId) {
            throw new IllegalArgumentException(what + " must be a UUID", notAnId);
        }
    }
}
