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
package com.lightningpom.pipeline.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.pipeline.core.enroll.EnrollmentCode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The use case is tested against in-memory adapters rather than a database. That is the point of
 * keeping the ports small: the second implementation of each seam is a test double, which is what
 * makes "an abstraction needs two adapters" checkable instead of aspirational.
 */
class CreateEnrollmentCodeUseCaseTest {

    private final Instant now = Instant.parse("2026-11-01T09:00:00Z");
    private final InMemoryCodes codes = new InMemoryCodes();
    private final RecordingAudit audit = new RecordingAudit();
    private final CreateEnrollmentCodeUseCase useCase =
            new CreateEnrollmentCodeUseCase(codes, audit, NoTransactionUnitOfWork.INSTANCE);

    @Test
    void anOwnerGetsASecretOnceAndTheStoreOnlyEverSeesItsDigest() {
        Principal owner = new Principal("alice", TenantId.STANDALONE, Set.of(Role.OWNER));

        EnrollmentCode code = useCase.create(owner, "web-01", Duration.ofMinutes(5), now);

        assertEquals(1, codes.saved.size());
        assertEquals(code.digest(), codes.saved.getFirst().digest());
        assertFalse(codes.saved.getFirst().digest().contains(code.secret()), "the secret must never be persisted");
        assertEquals("alice", codes.saved.getFirst().createdBy());
        assertEquals(1, audit.events.size());
        assertEquals(CreateEnrollmentCodeUseCase.ACTION, audit.events.getFirst().action());
    }

    @Test
    void aMachineNameLongerThanTheColumnIsRefusedBeforeAnyCodeExists() {
        // Both columns are VARCHAR(64) and MySQL's strict mode refuses the row, while SQLite stores the whole
        // thing: an operator who was allowed to mint a code for a 65-character machine would get an answer
        // here and a failure later, at the moment the machine tries to join.
        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> useCase.create(
                        new Principal("alice", TenantId.STANDALONE, Set.of(Role.OWNER)),
                        "m".repeat(65),
                        Duration.ofMinutes(5),
                        now));
        assertTrue(refused.getMessage().contains("64"), refused.getMessage());
        assertTrue(codes.saved.isEmpty(), "a refusal must not leave a code behind to be redeemed");
        assertTrue(audit.events.isEmpty(), "and must not claim anything on the chain");
    }

    @Test
    void anObserverCannotMintOneAndNothingIsWritten() {
        Principal observer = new Principal("viewer", TenantId.STANDALONE, Set.of(Role.OBSERVER));

        assertThrows(
                AuthorizationException.class, () -> useCase.create(observer, "web-01", Duration.ofMinutes(5), now));

        assertTrue(codes.saved.isEmpty());
        assertTrue(audit.events.isEmpty());
    }

    @Test
    void denyingBeforeWritingIsWhatMakesTheAuditTrustworthy() {
        Principal operator = new Principal("bob", TenantId.STANDALONE, Set.of(Role.OPERATOR));

        assertThrows(
                AuthorizationException.class, () -> useCase.create(operator, "web-01", Duration.ofMinutes(5), now));
        assertEquals(0, audit.events.size(), "a denied call must not leave a success record behind");

        useCase.create(
                new Principal("alice", TenantId.STANDALONE, Set.of(Role.OWNER)), "web-02", Duration.ofMinutes(5), now);
        assertTrue(audit.events.stream().anyMatch(event -> event.action().equals(CreateEnrollmentCodeUseCase.ACTION)));
    }

    private static final class InMemoryCodes implements EnrollmentCodeStore {
        final List<EnrollmentRecord> saved = new ArrayList<>();

        @Override
        public void save(EnrollmentRecord record) {
            saved.add(record);
        }

        @Override
        public Optional<EnrollmentRecord> find(String digest) {
            return saved.stream().filter(r -> r.digest().equals(digest)).findFirst();
        }

        @Override
        public Optional<EnrollmentRecord> redeem(String digest, Instant at) {
            throw new UnsupportedOperationException("not needed by this use case");
        }
    }

    @Test
    void actionNamesAreStableEnoughToGrepFor() {
        assertEquals("enrollment.code.create", CreateEnrollmentCodeUseCase.ACTION);
        assertEquals(Action.CREATE_ENROLLMENT_CODE.name(), "CREATE_ENROLLMENT_CODE");
    }
}
