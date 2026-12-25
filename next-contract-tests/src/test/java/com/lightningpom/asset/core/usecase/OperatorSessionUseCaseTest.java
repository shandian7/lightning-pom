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
package com.lightningpom.asset.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.identity.core.usecase.EvictOperatorSessionUseCase;
import com.lightningpom.identity.core.usecase.ListOperatorSessionsUseCase;
import com.lightningpom.identity.core.usecase.RecordOperatorLoginUseCase;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The two session routes and the login write, against an in-memory registry.
 *
 * <p>What is asserted here is the decision, not the transport: who may see the roster, which tenant bounds an
 * eviction, and that a successful sign-in replaces the row the browser was already carrying rather than leaving
 * a second one. The HTTP layer is covered by {@code OperatorApiTest}.
 */
class OperatorSessionUseCaseTest {

    private static final TenantId HOME = TenantId.STANDALONE;
    private static final TenantId ABROAD = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e6"));
    private static final Instant NOW = Instant.parse("2026-11-12T10:00:00Z");

    @Test
    void anOwnerSeesOnlyTheSessionsInTheTenantTheyAreStandingIn() {
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        sessions.register(UUID.randomUUID(), first, HOME, digest('a'), NOW);
        sessions.register(UUID.randomUUID(), second, HOME, digest('b'), NOW);
        sessions.register(UUID.randomUUID(), UUID.randomUUID(), ABROAD, digest('c'), NOW);

        ListOperatorSessionsUseCase list = new ListOperatorSessionsUseCase(sessions);

        assertEquals(
                2,
                list.page(owner(HOME), NOW, PageRequest.of(1, 20)).records().size(),
                "the roster is the tenant's, not the fleet's");
        assertEquals(
                1,
                list.page(owner(ABROAD), NOW, PageRequest.of(1, 20)).records().size(),
                "and another tenant answers for its own rows");
    }

    @Test
    void anObserverCannotSeeTheSessionRoster() {
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        Principal observer = new Principal(UUID.randomUUID().toString(), HOME, Set.of(Role.OBSERVER));

        assertThrows(
                AuthorizationException.class,
                () -> new ListOperatorSessionsUseCase(sessions).page(observer, NOW, PageRequest.of(1, 20)),
                "who is signed in is a roster, and the member roster is not an observer read either");
    }

    @Test
    void anOwnerEndsOneSessionAndTheRecordNamesIt() {
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        RecordingAudit audit = new RecordingAudit();
        UUID person = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        String digest = digest('d');
        sessions.register(sessionId, person, HOME, digest, NOW);

        new EvictOperatorSessionUseCase(sessions, audit, NoTransactionUnitOfWork.INSTANCE)
                .evict(owner(HOME), sessionId.toString(), NOW);

        assertFalse(sessions.hasRow(digest), "the next request carrying the token finds no row");
        AuditEvent event = audit.events.getFirst();
        assertEquals(EvictOperatorSessionUseCase.ACTION, event.action());
        assertEquals(AuditTargets.SESSION_ID + sessionId, event.target());
        assertTrue(event.detail().contains("signedOut=true"), event.detail());
        assertTrue(event.detail().contains("count=1"), event.detail());
    }

    @Test
    void anObserverCannotEndASession() {
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        RecordingAudit audit = new RecordingAudit();
        UUID sessionId = UUID.randomUUID();
        String digest = digest('e');
        sessions.register(sessionId, UUID.randomUUID(), HOME, digest, NOW);
        Principal observer = new Principal(UUID.randomUUID().toString(), HOME, Set.of(Role.OBSERVER));

        assertThrows(
                AuthorizationException.class,
                () -> new EvictOperatorSessionUseCase(sessions, audit, NoTransactionUnitOfWork.INSTANCE)
                        .evict(observer, sessionId.toString(), NOW));

        assertTrue(sessions.hasRow(digest), "the refusal reached neither the row nor the chain");
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void aSessionFromAnotherTenantIsNotEvictableThroughThisOne() {
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        RecordingAudit audit = new RecordingAudit();
        UUID sessionId = UUID.randomUUID();
        String digest = digest('f');
        sessions.register(sessionId, UUID.randomUUID(), ABROAD, digest, NOW);

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> new EvictOperatorSessionUseCase(sessions, audit, NoTransactionUnitOfWork.INSTANCE)
                        .evict(owner(HOME), sessionId.toString(), NOW));

        assertTrue(refused.getMessage().contains("no live session"), refused.getMessage());
        assertTrue(sessions.hasRow(digest), "an id outside the caller's tenant deletes nothing");
        assertTrue(audit.events.isEmpty(), "and a refusal is not a fact about the session");
    }

    @Test
    void anUnknownIdIsTheSameRefusal() {
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        RecordingAudit audit = new RecordingAudit();

        assertThrows(
                IllegalArgumentException.class,
                () -> new EvictOperatorSessionUseCase(sessions, audit, NoTransactionUnitOfWork.INSTANCE)
                        .evict(owner(HOME), UUID.randomUUID().toString(), NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> new EvictOperatorSessionUseCase(sessions, audit, NoTransactionUnitOfWork.INSTANCE)
                        .evict(owner(HOME), "not-an-id", NOW));
    }

    @Test
    void loginRegistersTheNewSessionAndRemovesTheTokenTheBrowserAlreadyHad() {
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        RecordingAudit audit = new RecordingAudit();
        UUID person = UUID.randomUUID();
        String oldDigest = digest('g');
        String newDigest = digest('h');
        sessions.register(UUID.randomUUID(), person, HOME, oldDigest, NOW);

        new RecordOperatorLoginUseCase(audit, NoTransactionUnitOfWork.INSTANCE, sessions)
                .record(owner(HOME), "127.0.0.1", oldDigest, newDigest, NOW.plusSeconds(1));

        assertFalse(sessions.hasRow(oldDigest), "the previous sign-in's row cannot outlive its session");
        assertTrue(sessions.hasRow(newDigest), "and the new session is live");
        assertTrue(
                sessions.calls.contains("deleteStale"),
                "the collector rides the one write every deployment makes often enough to keep the table bounded");
        assertEquals(RecordOperatorLoginUseCase.ACTION, audit.events.getFirst().action());
    }

    @Test
    void aFirstLoginHasNoPreviousTokenToRemove() {
        RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        String newDigest = digest('i');

        new RecordOperatorLoginUseCase(new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE, sessions)
                .record(owner(HOME), "127.0.0.1", null, newDigest, NOW);

        assertTrue(sessions.hasRow(newDigest));
        assertFalse(
                sessions.calls.stream().anyMatch(call -> call.equals("remove")),
                "there was nothing to remove, so the login must not pretend it removed one");
    }

    private static Principal owner(TenantId tenant) {
        return new Principal(UUID.randomUUID().toString(), tenant, Set.of(Role.OWNER));
    }

    private static String digest(char fill) {
        return String.valueOf(fill).repeat(64);
    }
}
