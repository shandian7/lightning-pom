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

import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;

/**
 * Runs a unit of work again when it lost a race against another writer.
 *
 * <p>Retrying has to happen outside the transaction (the failed one is rollback-only and cannot be
 * resumed), which is why this wraps the unit of work rather than sitting inside
 * {@code JdbcAuditRecorder}.
 *
 * <p>It is the second line, not the first. The audit chain allocates its sequence from one head row per
 * tenant, so concurrent appends for one tenant queue on that row instead of colliding across an index
 * range; what is left for this class is the residual — SQLite, where there is no row lock to ask for, and
 * the very first append for a tenant, where two upserts on a missing primary key can still deadlock
 * inside InnoDB.
 *
 * <p>Measured, not guessed: while the sequence came from reading the last audit row instead, eight writers
 * on one tenant spent 41 of 81 attempts on deadlocks, and twenty-four writers lost events after giving up
 * twelve rounds.
 *
 * <p>Only contention failures are retried. Any other failure is a bug or a real constraint, and
 * repeating it turns one error into ten.
 */
public final class RetryingUnitOfWork implements UnitOfWork {

    private static final Logger log = LoggerFactory.getLogger(RetryingUnitOfWork.class);

    static final int MAX_ATTEMPTS = 12;
    private static final long BACKOFF_MIN_MILLIS = 1;
    private static final long BACKOFF_MAX_MILLIS = 25;

    private final UnitOfWork delegate;

    public RetryingUnitOfWork(UnitOfWork delegate) {
        this.delegate = delegate;
    }

    @Override
    public <T> T run(Supplier<T> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                return delegate.run(work);
            } catch (DataAccessException failure) {
                if (attempt >= MAX_ATTEMPTS || !ConstraintViolations.isRetryableContention(failure)) {
                    throw failure;
                }
                log.debug("unit of work lost a race with another writer, retrying (attempt {})", attempt);
                backOff(attempt);
            }
        }
    }

    private static void backOff(int attempt) {
        long ceiling = Math.min(BACKOFF_MAX_MILLIS, BACKOFF_MIN_MILLIS * attempt * 2L);
        long millis = ThreadLocalRandom.current().nextLong(BACKOFF_MIN_MILLIS, ceiling + 1);
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while backing off to retry a lost race", e);
        }
    }
}
