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
package com.lightningpom.identity.controlplane.controller;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Role;
import com.lightningpom.identity.core.usecase.ListOwnTenantsUseCase;
import java.util.List;
import java.util.Set;

record TenantSelfServeView(boolean enabled, long maxCount, int tenantCount, boolean blocked) {}

record CreateTenantRequest(String displayName) {}

record MemberView(
        String id,
        String loginName,
        String displayName,
        List<String> roles,
        String status,
        boolean passwordChangeRequired,
        boolean mfaEnrolled) {}

record FormerMemberView(
        String id, String loginName, String displayName, long removedAtSeq, long removedAtEpochMillis) {}

record FormerMembersView(List<FormerMemberView> members, boolean complete, long eventsRead) {}

record MemberRequest(String userId, List<String> roles) {

    public MemberRequest {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId is required");
        }
    }

    public Set<Role> roleSet() {
        return TenantApiSupport.rolesOf(roles);
    }
}

record AddMemberRequest(String userId, String loginName, List<String> roles) {

    public Set<Role> roleSet() {
        return TenantApiSupport.rolesOf(roles);
    }
}

record SelectRequest(String tenant) {

    public SelectRequest {
        if (tenant == null || tenant.isBlank()) {
            throw new IllegalArgumentException("tenant is required");
        }
    }

    public TenantId tenantId() {
        return TenantId.parse(tenant);
    }
}

record TenantView(String tenant, List<String> roles, boolean current) {}

record TenantOption(String tenant, String displayName, List<String> roles, boolean current, String status) {

    static TenantOption of(ListOwnTenantsUseCase.TenantListing listing, TenantId active) {
        var membership = listing.membership();
        return new TenantOption(
                membership.tenant().toString(),
                listing.displayName().orElse(null),
                membership.roles().stream().map(Enum::name).sorted().toList(),
                membership.tenant().equals(active),
                listing.status().name());
    }
}

/** Shared role parsing for the tenant member request records. */
final class TenantApiSupport {

    private TenantApiSupport() {}

    static Set<Role> rolesOf(List<String> roles) {
        if (roles == null || roles.isEmpty()) {
            throw new IllegalArgumentException("roles must name at least one role");
        }
        return Set.copyOf(roles.stream().map(Role::parse).toList());
    }
}
