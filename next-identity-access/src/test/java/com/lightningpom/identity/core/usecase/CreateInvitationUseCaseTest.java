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
package com.lightningpom.identity.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.usecase.RecordingAudit;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.identity.InvitationRecord;
import com.lightningpom.core.identity.LoginNameAlreadyTakenException;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleEscalationException;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.identity.core.identity.InvitationCode;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Minting an invitation.
 *
 * <p>The assertions that matter: the secret appears once and never lands in the store or the chain, the login
 * name is fixed here rather than at acceptance time, and a name that already has an account is refused with the
 * sentence that tells the inviter what to do instead.
 */
class CreateInvitationUseCaseTest {

    private static final TenantId HOME = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000a1"));
    private static final Instant NOW = Instant.parse("2026-11-13T10:00:00Z");

    @Test
    void theSecretIsReturnedOnceAndOnlyItsDigestIsStored() {
        StubUserStore users = new StubUserStore();
        InMemoryAccountInvitationStore invitations = new InMemoryAccountInvitationStore();
        RecordingAudit audit = new RecordingAudit();
        CreateInvitationUseCase create =
                new CreateInvitationUseCase(users, invitations, audit, NoTransactionUnitOfWork.INSTANCE);

        CreateInvitationUseCase.Issued issued =
                create.create(owner(), "alice", "Alice", Set.of(Role.OPERATOR), Duration.ofHours(72), NOW);

        assertEquals(NOW.plus(Duration.ofHours(72)), issued.expiresAt());
        InvitationRecord stored = invitations.byId(issued.id()).orElseThrow();
        assertEquals(InvitationCode.digestOf(issued.code()), stored.digest(), "only the digest is written");
        assertEquals("alice", stored.loginName());
        assertFalse(stored.digest().contains(issued.code()), "the stored value is not the secret");
        String recorded =
                audit.events.getFirst().target() + audit.events.getFirst().detail();
        assertFalse(recorded.contains(issued.code()), "and the chain never holds it: " + recorded);
    }

    @Test
    void aLoginNameThatAlreadyHasAnAccountIsRefusedWithTheAlternative() {
        StubUserStore users = new StubUserStore();
        users.add("taken", "argon2-mock:x");
        CreateInvitationUseCase create = new CreateInvitationUseCase(
                users, new InMemoryAccountInvitationStore(), new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        LoginNameAlreadyTakenException refused = assertThrows(
                LoginNameAlreadyTakenException.class,
                () -> create.create(owner(), "taken", "Taken", Set.of(Role.OPERATOR), Duration.ofHours(72), NOW));
        assertTrue(
                refused.getMessage().contains("membership grant"),
                "the answer has to name the route that does work: " + refused.getMessage());
    }

    @Test
    void anInvitationWithNoRoleIsRefused() {
        CreateInvitationUseCase create = new CreateInvitationUseCase(
                new StubUserStore(),
                new InMemoryAccountInvitationStore(),
                new RecordingAudit(),
                NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                IllegalArgumentException.class,
                () -> create.create(owner(), "alice", "Alice", Set.of(), Duration.ofHours(72), NOW));
    }

    @Test
    void theTtlIsBoundedOnBothEnds() {
        CreateInvitationUseCase create = new CreateInvitationUseCase(
                new StubUserStore(),
                new InMemoryAccountInvitationStore(),
                new RecordingAudit(),
                NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                IllegalArgumentException.class,
                () -> create.create(owner(), "alice", "Alice", Set.of(Role.OPERATOR), Duration.ofMinutes(59), NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> create.create(owner(), "alice", "Alice", Set.of(Role.OPERATOR), Duration.ofHours(169), NOW));
        assertEquals(
                NOW.plus(Duration.ofHours(168)),
                create.create(owner(), "alice", "Alice", Set.of(Role.OPERATOR), Duration.ofHours(168), NOW)
                        .expiresAt(),
                "the ceiling itself is allowed");
    }

    @Test
    void aLimitedProvisionerCannotInviteAnOwner() {
        CreateInvitationUseCase create = new CreateInvitationUseCase(
                new StubUserStore(),
                new InMemoryAccountInvitationStore(),
                new RecordingAudit(),
                NoTransactionUnitOfWork.INSTANCE);
        PermissionContext.set(provisionerSnapshot());

        assertThrows(
                RoleEscalationException.class,
                () -> create.create(
                        owner(), "too.privileged", "Too Privileged", Set.of(Role.OWNER), Duration.ofHours(72), NOW));
    }

    @AfterEach
    void clearPermissions() {
        PermissionContext.clear();
    }

    @Test
    void anOperatorCannotInviteAnyone() {
        CreateInvitationUseCase create = new CreateInvitationUseCase(
                new StubUserStore(),
                new InMemoryAccountInvitationStore(),
                new RecordingAudit(),
                NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                AuthorizationException.class,
                () -> create.create(
                        new Principal(UUID.randomUUID().toString(), HOME, Set.of(Role.OPERATOR)),
                        "alice",
                        "Alice",
                        Set.of(Role.OBSERVER),
                        Duration.ofHours(72),
                        NOW));
    }

    @Test
    void theRecordedTargetNamesTheInvitedPersonAndTheRoles() {
        RecordingAudit audit = new RecordingAudit();
        CreateInvitationUseCase create = new CreateInvitationUseCase(
                new StubUserStore(), new InMemoryAccountInvitationStore(), audit, NoTransactionUnitOfWork.INSTANCE);

        create.create(owner(), "alice", "Alice", Set.of(Role.OWNER, Role.OPERATOR), Duration.ofHours(72), NOW);

        AuditEvent event = audit.events.getFirst();
        assertEquals(CreateInvitationUseCase.ACTION, event.action());
        assertTrue(event.target().contains("alice"));
        assertTrue(event.detail().contains("roles=OPERATOR,OWNER"), event.detail());
        assertEquals(
                List.of(CreateInvitationUseCase.ACTION),
                audit.events.stream().map(AuditEvent::action).toList());
    }

    private static Principal owner() {
        return new Principal(UUID.randomUUID().toString(), HOME, Set.of(Role.OWNER));
    }

    private static PermissionSnapshot provisionerSnapshot() {
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        return new PermissionSnapshot(Set.of(Action.PROVISION_USER), Set.of(), Set.of(), scopes, false, List.of());
    }
}
