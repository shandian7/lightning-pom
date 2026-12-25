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
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.OidcIdentityStore;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.identity.core.identity.OidcIdentity;
import com.lightningpom.identity.core.identity.OidcLoginRejectedException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The explicit binding door.
 *
 * <p>What matters here is whose account is written. The sign-in path may only bind a non-privileged account and a
 * claim may move it; this path binds the account the session already proved, so a claim that names somebody else is
 * not even consulted. The refusals are the other half: a subject already bound elsewhere is never moved, and
 * removing a binding ends what it opened.
 */
class BindOidcIdentityUseCaseTest {

    private static final TenantId HOME = TenantId.STANDALONE;
    private static final TenantId OTHER = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e8"));
    private static final String ISSUER = "https://id.example.test";
    private static final Instant NOW = Instant.parse("2026-11-12T10:00:00Z");

    @Test
    void bindingWritesTheSubjectToTheSignedInAccountAndAuditsIt() {
        StubUserStore users = new StubUserStore();
        UUID alice = users.add("alice", "hash");
        users.grant(alice, HOME, Set.of(Role.OWNER));
        Identities identities = new Identities();
        RecordingAudit audit = new RecordingAudit();
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();

        boolean written = useCase(users, identities, audit, sessions)
                .bind(principal(alice, HOME, Role.OWNER), identity("subject-alice", "admin"), NOW);

        assertTrue(written);
        assertEquals(alice, identities.findUserId(ISSUER, "subject-alice").orElseThrow());
        assertEquals(1, audit.events.size());
        assertEquals(
                BindOidcIdentityUseCase.BIND_ACTION, audit.events.getFirst().action());
        assertEquals("user/" + alice, audit.events.getFirst().target());
        assertTrue(
                audit.events.getFirst().detail().contains("via=explicit"),
                audit.events.getFirst().detail());
        assertTrue(sessions.calls.isEmpty(), "binding oneself changes no other session");
    }

    @Test
    void aSubjectAlreadyBoundToSomebodyElseIsRefused() {
        StubUserStore users = new StubUserStore();
        UUID alice = users.add("alice", "hash");
        UUID bob = users.add("bob", "hash");
        users.grant(alice, HOME, Set.of(Role.OWNER));
        Identities identities = new Identities();
        identities.prebind(bob, "subject-shared");

        OidcLoginRejectedException refused = assertThrows(
                OidcLoginRejectedException.class,
                () -> useCase(users, identities, new RecordingAudit(), new RecordingSessionRegistry())
                        .bind(principal(alice, HOME, Role.OWNER), identity("subject-shared", "alice"), NOW));

        assertEquals(OidcLoginRejectedException.Reason.BINDING_CONFLICT, refused.reason());
        assertEquals(bob, identities.findUserId(ISSUER, "subject-shared").orElseThrow());
    }

    @Test
    void bindingTheSameSubjectAgainIsTheRetryCaseNotAnError() {
        StubUserStore users = new StubUserStore();
        UUID alice = users.add("alice", "hash");
        users.grant(alice, HOME, Set.of(Role.OWNER));
        Identities identities = new Identities();
        identities.prebind(alice, "subject-alice");
        RecordingAudit audit = new RecordingAudit();

        boolean written = useCase(users, identities, audit, new RecordingSessionRegistry())
                .bind(principal(alice, HOME, Role.OWNER), identity("subject-alice", "alice"), NOW);

        assertFalse(written, "the row already existed");
        assertTrue(audit.events.isEmpty(), "a retry writes no second chain row");
    }

    @Test
    void aDisabledAccountCannotBind() {
        StubUserStore users = new StubUserStore();
        UUID alice = users.add("alice", "hash");
        users.grant(alice, HOME, Set.of(Role.OWNER));
        users.disable(alice);

        OidcLoginRejectedException refused = assertThrows(
                OidcLoginRejectedException.class,
                () -> useCase(users, new Identities(), new RecordingAudit(), new RecordingSessionRegistry())
                        .bind(principal(alice, HOME, Role.OWNER), identity("subject-alice", "alice"), NOW));

        assertEquals(OidcLoginRejectedException.Reason.DISABLED, refused.reason());
    }

    @Test
    void unbindingRemovesTheRowEndsEverySessionAndAuditsIt() {
        StubUserStore users = new StubUserStore();
        UUID alice = users.add("alice", "hash");
        users.grant(alice, HOME, Set.of(Role.OWNER));
        Identities identities = new Identities();
        identities.prebind(alice, "subject-alice");
        RecordingAudit audit = new RecordingAudit();
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();

        useCase(users, identities, audit, sessions).unbind(principal(alice, HOME, Role.OWNER), alice, ISSUER, NOW);

        assertTrue(identities.findUserId(ISSUER, "subject-alice").isEmpty());
        assertEquals(1, audit.events.size());
        assertEquals(
                BindOidcIdentityUseCase.UNBIND_ACTION, audit.events.getFirst().action());
        assertTrue(
                audit.events.getFirst().detail().contains("issuer=" + ISSUER),
                audit.events.getFirst().detail());
        assertTrue(
                sessions.calls.contains("revokeAll " + alice),
                "a binding that was wrong was also a way in; what it opened has to end");
    }

    @Test
    void unbindingIsBoundedByTheTenantTheOwnerStandsIn() {
        StubUserStore users = new StubUserStore();
        UUID alice = users.add("alice", "hash");
        UUID bob = users.add("bob", "hash");
        users.grant(alice, HOME, Set.of(Role.OWNER));
        users.grant(bob, OTHER, Set.of(Role.OBSERVER));
        Identities identities = new Identities();
        identities.prebind(bob, "subject-bob");

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> useCase(users, identities, new RecordingAudit(), new RecordingSessionRegistry())
                        .unbind(principal(alice, HOME, Role.OWNER), bob, ISSUER, NOW));

        assertEquals(UserStore.NOT_IN_THIS_TENANT, refused.getMessage());
        assertTrue(identities.findUserId(ISSUER, "subject-bob").isPresent(), "a refusal removes nothing");
    }

    @Test
    void unbindingIsAnOwnerAct() {
        StubUserStore users = new StubUserStore();
        UUID alice = users.add("alice", "hash");
        UUID bob = users.add("bob", "hash");
        users.grant(alice, HOME, Set.of(Role.OPERATOR));
        users.grant(bob, HOME, Set.of(Role.OBSERVER));
        Identities identities = new Identities();
        identities.prebind(bob, "subject-bob");

        assertThrows(
                AuthorizationException.class,
                () -> useCase(users, identities, new RecordingAudit(), new RecordingSessionRegistry())
                        .unbind(principal(alice, HOME, Role.OPERATOR), bob, ISSUER, NOW));

        assertTrue(identities.findUserId(ISSUER, "subject-bob").isPresent());
    }

    @Test
    void unbindingSomethingThatIsNotBoundIsAnAuthoredRefusal() {
        StubUserStore users = new StubUserStore();
        UUID alice = users.add("alice", "hash");
        users.grant(alice, HOME, Set.of(Role.OWNER));

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> useCase(users, new Identities(), new RecordingAudit(), new RecordingSessionRegistry())
                        .unbind(principal(alice, HOME, Role.OWNER), alice, ISSUER, NOW));

        assertTrue(refused.getMessage().contains("holds no binding"), refused.getMessage());
    }

    private static BindOidcIdentityUseCase useCase(
            StubUserStore users, Identities identities, RecordingAudit audit, RecordingSessionRegistry sessions) {
        return new BindOidcIdentityUseCase(users, identities, audit, NoTransactionUnitOfWork.INSTANCE, sessions);
    }

    private static Principal principal(UUID id, TenantId tenant, Role role) {
        return new Principal(id.toString(), tenant, Set.of(role));
    }

    private static OidcIdentity identity(String subject, String preferredUsername) {
        return new OidcIdentity(ISSUER, subject, preferredUsername, "alice@example.test", true);
    }

    private static final class Identities implements OidcIdentityStore {

        private final Map<String, UUID> bySubject = new HashMap<>();

        void prebind(UUID userId, String subject) {
            bySubject.put(ISSUER + "\u0000" + subject, userId);
        }

        @Override
        public Optional<UUID> findUserId(String issuer, String subject) {
            return Optional.ofNullable(bySubject.get(issuer + "\u0000" + subject));
        }

        @Override
        public boolean bindIfAbsent(UUID userId, String issuer, String subject, String email, Instant at) {
            String key = issuer + "\u0000" + subject;
            if (bySubject.containsKey(key)) {
                return false;
            }
            bySubject.put(key, userId);
            return true;
        }

        @Override
        public void recordLogin(UUID userId, String issuer, String subject, String email, Instant at) {
            // Not part of this path.
        }

        @Override
        public boolean unbind(UUID userId, String issuer) {
            return bySubject
                    .entrySet()
                    .removeIf(entry -> entry.getKey().startsWith(issuer + "\u0000")
                            && entry.getValue().equals(userId));
        }
    }
}
