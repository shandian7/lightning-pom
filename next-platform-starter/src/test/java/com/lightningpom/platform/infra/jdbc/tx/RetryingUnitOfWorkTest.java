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
package com.lightningpom.platform.infra.jdbc.tx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.port.UnitOfWork;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.BadSqlGrammarException;

/**
 * The retry rules for a lost constraint race, decided without needing two real databases to collide:
 * retry a conflict, never retry anything else, and stop trying eventually.
 *
 * <p>The fake is a class rather than a lambda because {@code UnitOfWork.run} is generic, and a generic
 * method is not a functional descriptor.
 */
class RetryingUnitOfWorkTest {

    @Test
    void anIntegrityConflictIsRetriedAndTheWorkRunsAgain() {
        Failing work = new Failing(duplicateKey(), 2);

        String result = new RetryingUnitOfWork(work).run(() -> "appended");

        assertEquals("appended", result);
        assertEquals(3, work.calls(), "two lost rounds, then the win");
    }

    @Test
    void anythingThatIsNotAConflictIsThrownBackImmediately() {
        Failing work = new Failing(
                new BadSqlGrammarException(
                        "select",
                        "SELECT * FROM nonexistent",
                        new SQLException("Table 'nonexistent' doesn't exist", "42S02", 1146)),
                1);

        assertThrows(BadSqlGrammarException.class, () -> new RetryingUnitOfWork(work).run(() -> "never"));
        assertEquals(1, work.calls(), "repeating a grammar error twelve times is not resilience");
    }

    @Test
    void retryingIsBoundedAndTheLastFailureIsWhatTheCallerSees() {
        Failing work = new Failing(duplicateKey(), Integer.MAX_VALUE);

        assertThrows(DuplicateKeyException.class, () -> new RetryingUnitOfWork(work).run(() -> "never"));
        assertEquals(RetryingUnitOfWork.MAX_ATTEMPTS, work.calls());
    }

    @Test
    void workThatNeverCollidesIsRunExactlyOnce() {
        Failing work = new Failing(null, 0);

        assertEquals("done", new RetryingUnitOfWork(work).run(() -> "done"));
        assertEquals(1, work.calls());
    }

    /**
     * Connector/J reports a deadlock as SQLState HY000 with vendor code 1213, not the standard 40001,
     * and Spring turns it into CannotAcquireLockException. This is the mapping that decides whether a
     * deadlocked append is retried or the operator gets an error, so it is pinned rather than assumed.
     */
    @Test
    void aMysqlDeadlockIsTreatedAsContentionNotAsABug() {
        AtomicInteger calls = new AtomicInteger();
        UnitOfWork deadlockedOnce = new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                if (calls.incrementAndGet() == 1) {
                    throw new CannotAcquireLockException(
                            "Deadlock found when trying to get lock",
                            new SQLException(
                                    "Deadlock found when trying to get lock; try restarting transaction",
                                    "HY000",
                                    1213));
                }
                return work.get();
            }
        };

        assertEquals("appended", new RetryingUnitOfWork(deadlockedOnce).run(() -> "appended"));
        assertEquals(2, calls.get());
    }

    private static DuplicateKeyException duplicateKey() {
        return new DuplicateKeyException(
                "PreparedStatementCallback; Duplicate entry 'x-7' for key 'PRIMARY'",
                new SQLException("Duplicate entry 'x-7' for key 'PRIMARY'", "23000", 1062));
    }

    private static final class Failing implements UnitOfWork {
        private final RuntimeException failure;
        private final int failuresBeforeSuccess;
        private final AtomicInteger calls = new AtomicInteger();

        Failing(RuntimeException failure, int failuresBeforeSuccess) {
            this.failure = failure;
            this.failuresBeforeSuccess = failuresBeforeSuccess;
        }

        @Override
        public <T> T run(Supplier<T> work) {
            int call = calls.incrementAndGet();
            if (failure != null && call <= failuresBeforeSuccess) {
                throw failure;
            }
            return work.get();
        }

        int calls() {
            return calls.get();
        }
    }
}
