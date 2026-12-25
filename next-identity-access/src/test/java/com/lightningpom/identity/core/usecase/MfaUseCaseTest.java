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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.usecase.RecordingAudit;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.MfaAlreadyEnrolledException;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.MfaPolicy;
import com.lightningpom.core.security.MfaSecretCipher;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.Totp;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.core.usecase.BeginMfaEnrollmentUseCase;
import com.lightningpom.core.usecase.ConfirmMfaEnrollmentUseCase;
import com.lightningpom.identity.core.identity.MfaLoginOutcome;
import com.lightningpom.identity.core.identity.MfaStatus;
import com.lightningpom.identity.core.identity.MfaUnavailableException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MfaUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-12T09:00:00Z");
    private static final UUID OWNER_ID = UUID.randomUUID();
    private static final Principal OWNER = new Principal(OWNER_ID.toString(), TenantId.STANDALONE, Set.of(Role.OWNER));
    private static final Principal OBSERVER =
            new Principal(OWNER_ID.toString(), TenantId.STANDALONE, Set.of(Role.OBSERVER));

    @Test
    void beginningStoresAPendingSecretThatIsNotYetAFactor() {
        Fixture fixture = new Fixture();
        fixture.users.put(OWNER_ID, "alice", Role.OWNER);

        BeginMfaEnrollmentUseCase.Enrollment enrollment = fixture.begin.begin(OWNER, NOW);

        assertEquals(32, enrollment.secret().length());
        assertTrue(enrollment.otpauthUri().startsWith("otpauth://totp/"));
        assertTrue(enrollment.otpauthUri().contains("secret=" + enrollment.secret()));
        assertTrue(fixture.store.find(OWNER_ID).isPresent());
        assertFalse(fixture.store.find(OWNER_ID).orElseThrow().confirmed());
    }

    @Test
    void staleOperationsCannotTouchAReplacementEnrollment() {
        Fixture fixture = new Fixture();
        fixture.users.put(OWNER_ID, "alice", Role.OWNER);
        fixture.store.savePending(OWNER_ID, "v1:first", Optional.empty(), NOW);
        fixture.store.savePending(OWNER_ID, "v1:second", Optional.of("v1:first"), NOW.plusSeconds(1));

        assertFalse(fixture.store.confirm(OWNER_ID, "v1:first", 10, NOW.plusSeconds(2)));
        assertTrue(fixture.store.confirm(OWNER_ID, "v1:second", 10, NOW.plusSeconds(2)));
        assertFalse(fixture.store.deleteIfMatches(OWNER_ID, "v1:first"));
        assertTrue(fixture.store.find(OWNER_ID).orElseThrow().confirmed());
    }

    @Test
    void confirmingProvesThePendingSecretAndEndsTheOtherSessions() {
        Fixture fixture = new Fixture();
        fixture.users.put(OWNER_ID, "alice", Role.OWNER);
        BeginMfaEnrollmentUseCase.Enrollment enrollment = fixture.begin.begin(OWNER, NOW);
        byte[] secret = Base64.getDecoder().decode(fixture.store.secret(OWNER_ID));

        fixture.confirm.confirm(OWNER, Totp.code(secret, Totp.stepAt(NOW)), "current-digest", NOW);

        assertTrue(fixture.store.find(OWNER_ID).orElseThrow().confirmed());
        assertEquals(List.of(ConfirmMfaEnrollmentUseCase.ACTION), fixture.audit.actions());
        assertTrue(fixture.sessions.calls.contains("revokeAllExcept " + OWNER_ID));
        assertThrows(MfaAlreadyEnrolledException.class, () -> fixture.begin.begin(OWNER, NOW));
        assertArrayEquals(
                secret,
                Base64.getDecoder().decode(fixture.store.secret(OWNER_ID)),
                "confirming proves the pending secret; it must not replace it with another one");
    }

    @Test
    void aHalfFinishedEnrollmentNeverAnswersALoginChallenge() {
        Fixture fixture = new Fixture();
        fixture.users.put(OWNER_ID, "alice", Role.OWNER);
        fixture.begin.begin(OWNER, NOW);

        assertEquals(MfaLoginOutcome.NOT_REQUIRED, fixture.verify.verify(OWNER, null, NOW));
        assertFalse(fixture.status.status(OWNER).enrolled());
        assertTrue(fixture.status.status(OWNER).pending());
    }

    @Test
    void aConfirmedFactorAnswersRequiredWrongAndReplayedDifferently() {
        Fixture fixture = new Fixture();
        byte[] secret = confirmed(fixture);
        String code = Totp.code(secret, Totp.stepAt(NOW));

        assertEquals(MfaLoginOutcome.REQUIRED, fixture.verify.verify(OWNER, null, NOW));
        assertEquals(MfaLoginOutcome.INVALID, fixture.verify.verify(OWNER, "000000", NOW));
        assertEquals(MfaLoginOutcome.OK, fixture.verify.verify(OWNER, code, NOW));
        assertEquals(MfaLoginOutcome.REPLAYED, fixture.verify.verify(OWNER, code, NOW));
    }

    @Test
    void anOwnerCannotDisableTheFactorThatTheRoleRequires() {
        Fixture fixture = new Fixture();
        fixture.users.put(OWNER_ID, "alice", Role.OWNER);
        confirmed(fixture);
        assertThrows(
                AuthorizationException.class, () -> fixture.disable.disable(OWNER, "123456", "current-digest", NOW));

        assertTrue(fixture.store.find(OWNER_ID).orElseThrow().confirmed());
    }

    /**
     * The factor is one global row, so the rule that protects it cannot be read from the tenant the request stands
     * in. This person is an OWNER elsewhere and an OBSERVER here; deleting the factor from the observer seat would
     * remove the second factor that still guards the tenant where they own.
     */
    @Test
    void aPrivilegedRoleInAnotherTenantClosesTheObserverSeat() {
        Fixture fixture = new Fixture();
        fixture.users.put(OWNER_ID, "alice", Role.OBSERVER);
        fixture.users.inOtherTenant(OWNER_ID, Role.OWNER);
        byte[] secret = confirmed(fixture);

        assertThrows(
                AuthorizationException.class,
                () -> fixture.disable.disable(OBSERVER, Totp.code(secret, Totp.stepAt(NOW)), "current-digest", NOW));

        assertTrue(fixture.store.find(OWNER_ID).orElseThrow().confirmed());
    }

    @Test
    void anObserverMayRemoveTheOptionalFactorWithACurrentCode() {
        Fixture fixture = new Fixture();
        byte[] secret = confirmed(fixture);

        fixture.disable.disable(OBSERVER, Totp.code(secret, Totp.stepAt(NOW)), "current-digest", NOW);

        assertTrue(fixture.store.find(OWNER_ID).isEmpty());
        assertEquals(List.of(DisableMfaUseCase.ACTION), fixture.audit.actions());
        assertTrue(fixture.sessions.calls.contains("revokeAllExcept " + OWNER_ID));
    }

    @Test
    void anOwnerMayRemoveAUserEnabledFactorWhenRoleEnforcementIsOff() {
        Fixture fixture = new Fixture();
        fixture.users.put(OWNER_ID, "alice", Role.OWNER);
        byte[] secret = confirmed(fixture);
        DisableMfaUseCase optional = new DisableMfaUseCase(
                fixture.store, fixture.cipher, fixture.audit, fixture.unitOfWork, fixture.sessions, fixture.users.port);

        optional.disable(OWNER, Totp.code(secret, Totp.stepAt(NOW)), "current-digest", NOW);

        assertTrue(fixture.store.find(OWNER_ID).isEmpty());
        assertEquals(List.of(DisableMfaUseCase.ACTION), fixture.audit.actions());
    }

    @Test
    void resetRequiresOwnerAndRefusesNamingYourself() {
        Fixture fixture = new Fixture();
        UUID target = UUID.randomUUID();
        Principal operator = new Principal(UUID.randomUUID().toString(), TenantId.STANDALONE, Set.of(Role.OPERATOR));
        assertThrows(AuthorizationException.class, () -> fixture.reset.reset(operator, target.toString(), NOW));

        assertThrows(IllegalArgumentException.class, () -> fixture.reset.reset(OWNER, OWNER_ID.toString(), NOW));
    }

    @Test
    void anOwnerResetClearsTheTargetEverywhereAndRecordsWhetherSomethingWasCleared() {
        Fixture fixture = new Fixture();
        UUID target = UUID.randomUUID();
        fixture.users.put(target, "bob", Role.OBSERVER);
        fixture.store.savePending(
                target, "v1:" + Base64.getEncoder().encodeToString(new byte[] {1}), Optional.empty(), NOW);

        fixture.reset.reset(OWNER, target.toString(), NOW);

        assertTrue(fixture.store.find(target).isEmpty());
        assertEquals(List.of(ResetMemberMfaUseCase.ACTION), fixture.audit.actions());
        assertTrue(fixture.sessions.calls.contains("revokeAll " + target));
    }

    @Test
    void theStatusReadHonoursTheEnforcementSwitchAndTheRoles() {
        Fixture fixture = new Fixture();
        assertTrue(fixture.status.status(OWNER).required());
        assertFalse(fixture.status.status(OBSERVER).required());
        assertTrue(MfaPolicy.requiredFor(Set.of(Role.OPERATOR)));

        MfaStatusUseCase relaxed = new MfaStatusUseCase(fixture.store, false);
        MfaStatus status = relaxed.status(OWNER);
        assertFalse(status.required());
    }

    @Test
    void anUnavailableCipherIsNeverTreatedAsNoFactor() {
        Fixture fixture = new Fixture();
        byte[] secret = confirmed(fixture);
        MfaSecretCipher broken = new MfaSecretCipher() {
            @Override
            public String encrypt(UUID userId, byte[] value) {
                throw new MfaUnavailableException("no key");
            }

            @Override
            public byte[] decrypt(UUID userId, String envelope) {
                throw new MfaUnavailableException("no key");
            }
        };
        VerifyMfaLoginUseCase verifyBroken = new VerifyMfaLoginUseCase(fixture.store, broken);
        assertThrows(
                MfaUnavailableException.class,
                () -> verifyBroken.verify(OWNER, Totp.code(secret, Totp.stepAt(NOW)), NOW));
    }

    @Test
    void aTenantOwnerCannotClearAPlatformAdministratorsFactor() {
        Fixture fixture = new Fixture();
        UUID target = UUID.randomUUID();
        fixture.users.put(target, "platform.person", Role.OBSERVER);
        fixture.store.savePending(
                target, "v1:" + Base64.getEncoder().encodeToString(new byte[] {1}), Optional.empty(), NOW);
        fixture.admins.grant(target);

        assertThrows(AuthorizationException.class, () -> fixture.reset.reset(OWNER, target.toString(), NOW));

        assertTrue(fixture.store.find(target).isPresent(), "the cross-boundary attempt removed the factor");
        assertTrue(fixture.audit.actions().isEmpty(), "or recorded a reset that did not happen");
    }

    @Test
    void aPlatformAdministratorMayClearAPlatformAdministratorsFactor() {
        Fixture fixture = new Fixture();
        UUID target = UUID.randomUUID();
        fixture.users.put(target, "platform.person", Role.OBSERVER);
        fixture.store.savePending(
                target, "v1:" + Base64.getEncoder().encodeToString(new byte[] {1}), Optional.empty(), NOW);
        fixture.admins.grant(OWNER_ID);
        fixture.admins.grant(target);

        fixture.reset.reset(OWNER, target.toString(), NOW);

        assertTrue(fixture.store.find(target).isEmpty());
    }

    private static byte[] confirmed(Fixture fixture) {
        byte[] secret = Totp.newSecret();
        fixture.store.savePending(OWNER_ID, "v1:" + Base64.getEncoder().encodeToString(secret), Optional.empty(), NOW);
        fixture.store.confirm(
                OWNER_ID, fixture.store.find(OWNER_ID).orElseThrow().secretCiphertext(), 0, NOW);
        return secret;
    }

    private static final class Fixture {
        final FakeStore store = new FakeStore();
        final RecordingAudit audit = new RecordingAudit();
        final RecordingSessionRegistry sessions = new RecordingSessionRegistry();
        final FakeUsers users = new FakeUsers();
        final FakeAdmins admins = new FakeAdmins();
        final MfaSecretCipher cipher = new Base64Cipher();
        final NoTransactionUnitOfWork unitOfWork = NoTransactionUnitOfWork.INSTANCE;
        final MfaStatusUseCase status = new MfaStatusUseCase(store, true);
        final BeginMfaEnrollmentUseCase begin = new BeginMfaEnrollmentUseCase(store, cipher, users.port);
        final ConfirmMfaEnrollmentUseCase confirm =
                new ConfirmMfaEnrollmentUseCase(store, cipher, audit, unitOfWork, sessions);
        final DisableMfaUseCase disable =
                new DisableMfaUseCase(store, cipher, audit, unitOfWork, sessions, users.port, true);
        final ResetMemberMfaUseCase reset =
                new ResetMemberMfaUseCase(users.port, store, audit, unitOfWork, sessions, admins);
        final VerifyMfaLoginUseCase verify = new VerifyMfaLoginUseCase(store, cipher);
    }

    private static final class FakeAdmins implements PlatformAdminStore {

        private final Set<UUID> ids = new HashSet<>();

        void grant(UUID id) {
            ids.add(id);
        }

        @Override
        public boolean exists(UUID userId) {
            return ids.contains(userId);
        }

        @Override
        public List<UUID> list() {
            return List.copyOf(ids);
        }

        @Override
        public void grant(UUID userId, String actor, Instant now) {
            ids.add(userId);
        }

        @Override
        public void revokeUnlessLast(UUID userId) {
            ids.remove(userId);
        }
    }

    private static final class FakeUsers {
        private final Map<UUID, UserAccount> accounts = new HashMap<>();
        private final Map<UUID, Set<Role>> roles = new HashMap<>();
        private final Map<UUID, Map<TenantId, Set<Role>>> elsewhere = new HashMap<>();
        final UserStore port = (UserStore) Proxy.newProxyInstance(
                FakeUsers.class.getClassLoader(), new Class<?>[] {UserStore.class}, (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "findById" -> Optional.ofNullable(accounts.get((UUID) args[0]));
                        case "rolesOf" -> roles.getOrDefault((UUID) args[0], Set.of());
                        case "membershipsOf" -> {
                            UUID id = (UUID) args[0];
                            ArrayList<UserStore.Membership> memberships = new ArrayList<>();
                            Set<Role> here = roles.getOrDefault(id, Set.of());
                            if (!here.isEmpty()) {
                                memberships.add(new UserStore.Membership(TenantId.STANDALONE, here));
                            }
                            elsewhere
                                    .getOrDefault(id, Map.of())
                                    .forEach((tenant, held) -> memberships.add(new UserStore.Membership(tenant, held)));
                            yield List.copyOf(memberships);
                        }
                        case "toString" -> "FakeUsers";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });

        void inOtherTenant(UUID id, Role... assigned) {
            elsewhere
                    .computeIfAbsent(id, key -> new HashMap<>())
                    .put(new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000e8")), Set.of(assigned));
        }

        void put(UUID id, String loginName, Role... assigned) {
            accounts.put(id, UserAccount.local(id, loginName, loginName, "hash", NOW));
            roles.put(id, Set.of(assigned));
        }
    }

    private static final class FakeStore implements MfaStore {
        private final Map<UUID, MfaRecord> rows = new HashMap<>();

        @Override
        public Optional<MfaRecord> find(UUID userId) {
            return Optional.ofNullable(rows.get(userId));
        }

        @Override
        public boolean savePending(UUID userId, String ciphertext, Optional<String> expectedCiphertext, Instant at) {
            MfaRecord current = rows.get(userId);
            if (expectedCiphertext.isEmpty()) {
                if (current != null) {
                    return false;
                }
            } else if (current == null
                    || current.confirmed()
                    || !current.secretCiphertext().equals(expectedCiphertext.get())) {
                return false;
            }
            rows.put(userId, new MfaRecord(ciphertext, null, 0));
            return true;
        }

        @Override
        public boolean confirm(UUID userId, String expectedCiphertext, long step, Instant at) {
            MfaRecord current = rows.get(userId);
            if (current == null
                    || current.confirmed()
                    || !current.secretCiphertext().equals(expectedCiphertext)) {
                return false;
            }
            rows.put(userId, new MfaRecord(current.secretCiphertext(), at, step));
            return true;
        }

        @Override
        public boolean consumeStep(UUID userId, String expectedCiphertext, long step, Instant at) {
            MfaRecord current = rows.get(userId);
            if (current == null
                    || !current.confirmed()
                    || !current.secretCiphertext().equals(expectedCiphertext)
                    || step <= current.lastUsedStep()) {
                return false;
            }
            rows.put(userId, new MfaRecord(current.secretCiphertext(), current.confirmedAt(), step));
            return true;
        }

        @Override
        public boolean deleteIfMatches(UUID userId, String expectedCiphertext) {
            MfaRecord current = rows.get(userId);
            if (current == null
                    || !current.confirmed()
                    || !current.secretCiphertext().equals(expectedCiphertext)) {
                return false;
            }
            return rows.remove(userId) != null;
        }

        @Override
        public boolean delete(UUID userId) {
            return rows.remove(userId) != null;
        }

        String secret(UUID userId) {
            return rows.get(userId).secretCiphertext().substring("v1:".length());
        }
    }

    private static final class Base64Cipher implements MfaSecretCipher {
        @Override
        public String encrypt(UUID userId, byte[] secret) {
            return "v1:" + Base64.getEncoder().encodeToString(secret);
        }

        @Override
        public byte[] decrypt(UUID userId, String envelope) {
            return Base64.getDecoder().decode(envelope.substring("v1:".length()));
        }
    }
}
