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
package com.lightningpom.identity.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.credential.CredentialRotationStore;
import com.lightningpom.core.identity.SessionAccountState;
import com.lightningpom.core.identity.SessionAccountStateStore;
import com.lightningpom.core.identity.TenantRecord;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Identity's shared-kernel reads and credential-rotation rows, as the other services reach them.
 *
 * <p>The roster, the per-tenant role tables and the session registry are this service's rows; a sibling
 * service that needs one of those facts asks through this door instead of opening its own connection to
 * the tables. These are internal routes and the deployment must keep them off the public edge.
 */
@RestController
@RequestMapping("/internal/identity")
public class IdentityReadInternalController {

    private final TenantStore tenants;
    private final UserStore users;
    private final PlatformAdminStore platformAdmins;
    private final PermissionResolver permissions;
    private final SessionRegistry sessions;
    private final SessionAccountStateStore accountStates;
    private final CredentialRotationStore rotation;

    public IdentityReadInternalController(
            TenantStore tenants,
            UserStore users,
            PlatformAdminStore platformAdmins,
            PermissionResolver permissions,
            SessionRegistry sessions,
            SessionAccountStateStore accountStates,
            CredentialRotationStore rotation) {
        this.tenants = tenants;
        this.users = users;
        this.platformAdmins = platformAdmins;
        this.permissions = permissions;
        this.sessions = sessions;
        this.accountStates = accountStates;
        this.rotation = rotation;
    }

    /** One tenant's lifecycle state. */
    @PostMapping("/tenant/status")
    public TenantStatus tenantStatus(@RequestBody TenantRef request) {
        return tenants.statusOf(TenantId.parse(request.tenant()));
    }

    /** The tenant roster; a sibling service sweeps tenants through it instead of reading the table. */
    @PostMapping("/tenant/list")
    public List<TenantRecord> tenantList() {
        return tenants.listAll();
    }

    /** One tenant's display name, if a row exists. */
    @PostMapping("/tenant/display-name")
    public DisplayName tenantDisplayName(@RequestBody TenantRef request) {
        return new DisplayName(
                tenants.displayNameOf(TenantId.parse(request.tenant())).orElse(null));
    }

    /** Registers one tenant; the id is already minted by the caller. */
    @PostMapping("/tenant/create")
    public void tenantCreate(@RequestBody CreateTenantRequest request) {
        tenants.create(
                TenantId.parse(request.tenant()),
                request.displayName(),
                Instant.ofEpochMilli(request.nowEpochMillis()));
    }

    /** The readable names of the accounts among these ids; absent and malformed ids are simply left out. */
    @PostMapping("/user/names")
    public Map<String, String> userNames(@RequestBody NamesRequest request) {
        Map<String, String> names = new LinkedHashMap<>();
        if (request.ids() == null) {
            return names;
        }
        for (String text : request.ids()) {
            if (text == null || text.isBlank()) {
                continue;
            }
            try {
                UUID id = UUID.fromString(text);
                users.findById(id).ifPresent(account -> names.put(text, readable(account)));
            } catch (IllegalArgumentException malformed) {
                // An id that is not a UUID names no account and is absent from the answer.
            }
        }
        return names;
    }

    /** One person's roles in one tenant. */
    @PostMapping("/user/roles")
    public Set<Role> userRoles(@RequestBody RolesRequest request) {
        return users.rolesOf(UUID.fromString(request.userId()), TenantId.parse(request.tenant()));
    }

    private static String readable(UserAccount account) {
        if (account.displayName() != null && !account.displayName().isBlank()) {
            return account.displayName();
        }
        return account.loginName();
    }

    /** Whether an account is on the platform-administrator list. */
    @PostMapping("/platform-admin/exists")
    public Flag platformAdminExists(@RequestBody UserRef request) {
        return new Flag(platformAdmins.exists(UUID.fromString(request.userId())));
    }

    /** The platform-administrator list. */
    @PostMapping("/platform-admin/list")
    public List<UUID> platformAdminList() {
        return platformAdmins.list();
    }

    /** Adds one account to the platform-administrator list. */
    @PostMapping("/platform-admin/grant")
    public void platformAdminGrant(@RequestBody GrantAdminRequest request) {
        platformAdmins.grant(
                UUID.fromString(request.userId()), request.actor(), Instant.ofEpochMilli(request.nowEpochMillis()));
    }

    /** Removes one account from the platform-administrator list unless it is the last one. */
    @PostMapping("/platform-admin/revoke")
    public void platformAdminRevoke(@RequestBody UserRef request) {
        platformAdmins.revokeUnlessLast(UUID.fromString(request.userId()));
    }

    /** One caller's effective permissions in one tenant. */
    @PostMapping("/permission/resolve")
    public PermissionSnapshot permissionResolve(@RequestBody PermissionRef request) {
        return permissions.resolve(TenantId.parse(request.tenant()), request.userId());
    }

    /** Whether the member has gone through role assignment; an empty role set then means deny. */
    @PostMapping("/permission/is-managed")
    public Flag permissionIsManaged(@RequestBody PermissionRef request) {
        return new Flag(permissions.isManaged(TenantId.parse(request.tenant()), request.userId()));
    }

    /** Whether a session token digest still names a live registry row. */
    @PostMapping("/session/is-live")
    public Flag sessionIsLive(@RequestBody DigestRef request) {
        return new Flag(sessions.isLive(request.digest()));
    }

    /**
     * The request-level account state for a digest, bound to the caller's id. The edge asks this before it decides
     * anything about the signed-in account, so an eviction, a reset password or a fresh enrollment is visible at
     * its next request rather than at whatever instance happens to hold the socket.
     */
    @PostMapping("/session/account-state")
    public ResponseEntity<SessionAccountState> sessionAccountState(@RequestBody SessionAccountStateRef request) {
        return accountStates
                .findForSession(request.digest(), UUID.fromString(request.userId()))
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** Records activity against a live session row; the conditional update makes the once-a-minute write a no-op. */
    @PostMapping("/session/touch")
    public void sessionTouch(@RequestBody TouchRequest request) {
        sessions.touch(request.digest(), Instant.ofEpochMilli(request.nowEpochMillis()));
    }

    /** Takes the platform rotation guard's row lock. */
    @PostMapping("/credential-rotation/lock")
    public void rotationLock() {
        rotation.lock();
    }

    /** Every sealed row the rotation pass rewrites. */
    @PostMapping("/credential-rotation/secret-rows")
    public List<CredentialRotationStore.SecretRow> rotationSecretRows() {
        return rotation.secretRows();
    }

    /** Replaces one row's ciphertext and key version. */
    @PostMapping("/credential-rotation/replace")
    public void rotationReplace(@RequestBody CredentialRotationStore.SecretRow row) {
        rotation.replace(row.table(), row.tenant(), row.handle(), row.ciphertext(), row.keyVersion());
    }

    /** How many rows still name each key version. */
    @PostMapping("/credential-rotation/counts")
    public Map<Integer, CredentialRotationStore.VersionCounts> rotationCounts() {
        return rotation.countsByVersion();
    }

    public record TenantRef(String tenant) {}

    public record DisplayName(String displayName) {}

    public record CreateTenantRequest(String tenant, String displayName, long nowEpochMillis) {}

    public record UserRef(String userId) {}

    public record NamesRequest(List<String> ids) {}

    public record RolesRequest(String userId, String tenant) {}

    public record GrantAdminRequest(String userId, String actor, long nowEpochMillis) {}

    public record PermissionRef(String tenant, String userId) {}

    public record DigestRef(String digest) {}

    public record SessionAccountStateRef(String digest, String userId) {}

    public record TouchRequest(String digest, long nowEpochMillis) {}

    public record Flag(boolean value) {}
}
