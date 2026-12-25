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
package com.lightningpom.identity.infra.jdbc.throttle;

import com.lightningpom.core.port.LoginThrottle;
import java.time.Duration;
import java.time.Instant;

/**
 * Adapts the asset-operations clustered throttle to the identity-access port the conformance suite is
 * written against. The split copied the port into both services (the contract belongs to identity, the
 * clustered adapter stays with asset), so this bridge is only needed where a test exercises the asset
 * adapter through the identity suite. The two ports have the same shape; only the nested reservation
 * type differs, and that is converted here.
 */
final class IdentityLoginThrottleAdapter implements LoginThrottle {

    private final com.lightningpom.core.port.LoginThrottle delegate;

    IdentityLoginThrottleAdapter(com.lightningpom.core.port.LoginThrottle delegate) {
        this.delegate = delegate;
    }

    @Override
    public AttemptReservation tryAcquire(String key, Instant at, int maxFailures, Duration window) {
        com.lightningpom.core.port.LoginThrottle.AttemptReservation reservation =
                delegate.tryAcquire(key, at, maxFailures, window);
        return reservation == null ? null : new AttemptReservation(reservation.key(), reservation.sequence());
    }

    @Override
    public void release(AttemptReservation reservation) {
        delegate.release(new com.lightningpom.core.port.LoginThrottle.AttemptReservation(
                reservation.key(), reservation.sequence()));
    }

    @Override
    public void clearOnSuccess(AttemptReservation reservation) {
        delegate.clearOnSuccess(new com.lightningpom.core.port.LoginThrottle.AttemptReservation(
                reservation.key(), reservation.sequence()));
    }
}
