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
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.identity.core.identity.AcceptInvitationUseCase;
import com.lightningpom.identity.core.identity.AccountPolicy;
import com.lightningpom.identity.core.identity.InvitationCode;
import com.lightningpom.identity.core.identity.InvitationRejectedException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * Accepting an invitation.
 *
 * <p>The refusals are the design: unknown, expired, accepted and revoked answer one exception because the
 * secret is a credential, while a weak password and a taken name are specific because only a usable invitation
 * ever reaches them. The success case has to leave an account that can sign in immediately - local, not owing a
 * rotation - and a membership that matches the invitation rather than anything the request said.
 */
class AcceptInvitationUseCaseTest {

    private static final TenantId HOME = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000b1"));
    private static final Instant NOW = Instant.parse("2026-11-13T11:00:00Z");
    private static final String SECRET = "a-long-enough-secret-1";

    @Test
    void aUsableInvitationCreatesTheAccountAndTheMembershipItNamed() {
        Fixture fixture = new Fixture();
        InvitationCode code = fixture.invite("alice", Set.of(Role.OPERATOR), NOW.plus(Duration.ofHours(72)));

        AcceptInvitationUseCase.Accepted accepted = fixture.accept.accept(code.secret(), SECRET.toCharArray(), NOW);

        assertEquals("alice", accepted.account().loginName());
        assertEquals(HOME, accepted.tenant());
        assertEquals(Set.of(Role.OPERATOR), accepted.roles());
        UserAccount stored = fixture.users.account(accepted.account().id()).orElseThrow();
        assertEquals("argon2-mock:" + SECRET, stored.passwordHash());
        assertFalse(stored.passwordChangeRequired(), "the person chose this secret themselves");
        assertTrue(stored.hasLocalSecret());
        assertEquals(Set.of(Role.OPERATOR), fixture.users.grantedTo(stored.id(), HOME));
        assertEquals(
                List.of(AcceptInvitationUseCase.ACTION),
                fixture.audit.events.stream().map(AuditEvent::action).toList());
        assertFalse(fixture.invitations.find(code.digest()).orElseThrow().usable(NOW), "the invitation is spent");
    }

    @Test
    void anUnknownSecretIsRefusedWithTheOneSentence() {
        Fixture fixture = new Fixture();
        fixture.invite("alice", Set.of(Role.OPERATOR), NOW.plus(Duration.ofHours(72)));

        assertThrows(
                InvitationRejectedException.class,
                () -> fixture.accept.accept("some-other-secret", SECRET.toCharArray(), NOW));
        assertTrue(fixture.users.findByLogin("alice").isEmpty(), "nothing is created for a refusal");
    }

    @Test
    void anExpiredInvitationIsRefused() {
        Fixture fixture = new Fixture();
        InvitationCode code = fixture.invite("alice", Set.of(Role.OPERATOR), NOW.plusSeconds(10));

        assertThrows(
                InvitationRejectedException.class,
                () -> fixture.accept.accept(code.secret(), SECRET.toCharArray(), NOW.plusSeconds(11)));
    }

    @Test
    void aRevokedInvitationIsRefused() {
        Fixture fixture = new Fixture();
        InvitationCode code = fixture.invite("alice", Set.of(Role.OPERATOR), NOW.plus(Duration.ofHours(72)));
        UUID id = fixture.invitations.find(code.digest()).orElseThrow().id();
        fixture.invitations.forceState(id, null, NOW);

        assertThrows(
                InvitationRejectedException.class,
                () -> fixture.accept.accept(code.secret(), SECRET.toCharArray(), NOW));
    }

    @Test
    void anAlreadyAcceptedInvitationCannotBeAcceptedTwice() {
        Fixture fixture = new Fixture();
        InvitationCode code = fixture.invite("alice", Set.of(Role.OPERATOR), NOW.plus(Duration.ofHours(72)));
        fixture.accept.accept(code.secret(), SECRET.toCharArray(), NOW);

        assertThrows(
                InvitationRejectedException.class,
                () -> fixture.accept.accept(code.secret(), SECRET.toCharArray(), NOW));
    }

    /**
     * The race the conditional UPDATE exists for, exercised through the use case: two browsers spend the same
     * secret at the same moment, exactly one account is created, and the other is told the invitation is no longer
     * usable rather than being handed a second account.
     */
    @Test
    void twoAcceptorsRacingTheSameSecretCreateOneAccount() throws Exception {
        Fixture fixture = new Fixture();
        InvitationCode code = fixture.invite("alice", Set.of(Role.OPERATOR), NOW.plus(Duration.ofHours(72)));
        ExecutorService pool = Executors.newFixedThreadPool(
                2, Thread.ofPlatform().name("invitation-acceptance-test-", 0).factory());
        CountDownLatch start = new CountDownLatch(1);
        try {
            Callable<Boolean> attempt = () -> {
                start.await();
                try {
                    fixture.accept.accept(code.secret(), SECRET.toCharArray(), NOW);
                    return true;
                } catch (InvitationRejectedException | LoginNameAlreadyTakenException _) {
                    // The loser's answer depends on where it lost: first to the transaction hears "another
                    // acceptance claimed the invitation"; a step slower hears the name check, whose sentence
                    // is the honest one for an account that already exists. Both are refusals, not successes.
                    return false;
                }
            };
            Future<Boolean> first = pool.submit(attempt);
            Future<Boolean> second = pool.submit(attempt);
            start.countDown();

            int accepted = (first.get() ? 1 : 0) + (second.get() ? 1 : 0);
            assertEquals(1, accepted, "exactly one acceptor may spend the secret");
            assertTrue(fixture.users.findByLogin("alice").isPresent(), "the winner created the account");
            assertFalse(
                    fixture.invitations.find(code.digest()).orElseThrow().usable(NOW),
                    "the secret is spent exactly once, whichever acceptor it was");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aWeakPasswordIsRefusedWithTheLengthRule() {
        Fixture fixture = new Fixture();
        InvitationCode code = fixture.invite("alice", Set.of(Role.OPERATOR), NOW.plus(Duration.ofHours(72)));

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class, () -> fixture.accept.accept(code.secret(), "short".toCharArray(), NOW));
        assertTrue(refused.getMessage().contains(String.valueOf(AccountPolicy.MIN_PASSWORD_LENGTH)));
        assertTrue(
                fixture.invitations.find(code.digest()).orElseThrow().usable(NOW),
                "a refused password leaves the invitation usable");
    }

    @Test
    void aLoginNameTakenSinceTheInvitationWasSentIsRefusedWithTheAlternative() {
        Fixture fixture = new Fixture();
        InvitationCode code = fixture.invite("alice", Set.of(Role.OPERATOR), NOW.plus(Duration.ofHours(72)));
        fixture.users.add("alice", "argon2-mock:whoever-got-here-first");

        LoginNameAlreadyTakenException refused = assertThrows(
                LoginNameAlreadyTakenException.class,
                () -> fixture.accept.accept(code.secret(), SECRET.toCharArray(), NOW));
        assertTrue(refused.getMessage().contains("grant"), () -> refused.getMessage());
        assertTrue(
                fixture.invitations.find(code.digest()).orElseThrow().usable(NOW),
                "the invitation is not burned by a name collision");
    }

    @Test
    void anInvitationFromASuspendedTenantCreatesNothingAndRemainsUsable() {
        Fixture fixture = new Fixture();
        InvitationCode code = fixture.invite("alice", Set.of(Role.OPERATOR), NOW.plus(Duration.ofHours(72)));
        fixture.tenants.setStatus(HOME, TenantStatus.SUSPENDED);

        InvitationRejectedException refused = assertThrows(
                InvitationRejectedException.class,
                () -> fixture.accept.accept(code.secret(), SECRET.toCharArray(), NOW));

        assertTrue(refused.getMessage().contains("not active"));
        assertTrue(fixture.users.findByLogin("alice").isEmpty());
        assertTrue(fixture.invitations.find(code.digest()).orElseThrow().usable(NOW));
        assertTrue(fixture.audit.events.isEmpty());
    }

    @Test
    void theAuditNamesTheNewAccountAndNeverTheSecret() {
        Fixture fixture = new Fixture();
        InvitationCode code = fixture.invite("alice", Set.of(Role.OPERATOR), NOW.plus(Duration.ofHours(72)));

        fixture.accept.accept(code.secret(), SECRET.toCharArray(), NOW);

        AuditEvent event = fixture.audit.events.getFirst();
        String text = event.target() + event.detail();
        assertTrue(text.contains("alice"), text);
        assertTrue(text.contains("roles=OPERATOR"), text);
        assertFalse(text.contains(code.secret()) || text.contains(SECRET), "never a secret: " + text);
    }

    private static final class Fixture {

        final StubUserStore users = new StubUserStore();
        final InMemoryAccountInvitationStore invitations = new InMemoryAccountInvitationStore();
        final Tenants tenants = new Tenants();
        final RecordingAudit audit = new RecordingAudit();
        final AcceptInvitationUseCase accept = new AcceptInvitationUseCase(
                users, invitations, tenants, new TestHasher(), audit, NoTransactionUnitOfWork.INSTANCE);

        InvitationCode invite(String loginName, Set<Role> roles, Instant expiresAt) {
            InvitationCode code = InvitationCode.issue(Duration.between(NOW, expiresAt), NOW);
            invitations.save(new InvitationRecord(
                    UUID.randomUUID(),
                    code.digest(),
                    HOME,
                    loginName,
                    loginName.toUpperCase(Locale.ROOT),
                    roles,
                    UUID.randomUUID().toString(),
                    NOW,
                    expiresAt,
                    null,
                    null));
            return code;
        }
    }

    private static final class Tenants implements TenantStore {

        private final Map<TenantId, TenantStatus> statuses = new HashMap<>();

        @Override
        public void create(TenantId tenant, String displayName, Instant at) {}

        @Override
        public Optional<String> displayNameOf(TenantId tenant) {
            return Optional.empty();
        }

        @Override
        public TenantStatus statusOf(TenantId tenant) {
            return statuses.getOrDefault(tenant, TenantStatus.ACTIVE);
        }

        @Override
        public void setStatus(TenantId tenant, TenantStatus status) {
            statuses.put(tenant, status);
        }
    }

    private static final class TestHasher implements PasswordHasher {

        @Override
        public String hash(char[] password) {
            return "argon2-mock:" + new String(password);
        }

        @Override
        public boolean matches(char[] password, String encoded) {
            return hash(password).equals(encoded);
        }

        @Override
        public void burn(char[] password) {
            Arrays.fill(password, (char) 0);
        }
    }
}
