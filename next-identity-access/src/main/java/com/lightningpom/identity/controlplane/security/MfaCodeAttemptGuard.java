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
package com.lightningpom.identity.controlplane.security;

import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.core.identity.MfaVerifyThrottledException;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import org.springframework.dao.DataAccessException;

/** One shared attempt budget for every route that proves a six-digit authenticator code. */
public final class MfaCodeAttemptGuard {

    private final LoginThrottle throttle;
    private final Clock clock;

    public MfaCodeAttemptGuard(LoginThrottle throttle, Clock clock) {
        this.throttle = throttle;
        this.clock = clock;
    }

    public Attempt acquire(Principal caller, HttpServletRequest request) {
        var now = clock.instant();
        String sourceKey = LoginThrottle.keyFor(request.getRemoteAddr(), "mfa:" + caller.id(), caller.tenant());
        String accountKey = LoginThrottle.accountKeyForUser(caller.id());
        LoginThrottle.AttemptReservation source =
                throttle.tryAcquire(sourceKey, now, LoginThrottle.MAX_FAILURES, LoginThrottle.WINDOW);
        if (source == null) {
            throw new MfaVerifyThrottledException();
        }
        try {
            LoginThrottle.AttemptReservation account = throttle.tryAcquire(
                    accountKey, now, LoginThrottle.ACCOUNT_MAX_FAILURES, LoginThrottle.ACCOUNT_WINDOW);
            if (account == null) {
                throttle.release(source);
                throw new MfaVerifyThrottledException();
            }
            return new Attempt(source, account);
        } catch (MfaVerifyThrottledException refused) {
            throw refused;
        } catch (DataAccessException failure) {
            throttle.release(source);
            throw failure;
        }
    }

    public void clearOnSuccess(Attempt attempt) {
        throttle.clearOnSuccess(attempt.source());
        throttle.clearOnSuccess(attempt.account());
    }

    public void release(Attempt attempt) {
        throttle.release(attempt.source());
        throttle.release(attempt.account());
    }

    public record Attempt(LoginThrottle.AttemptReservation source, LoginThrottle.AttemptReservation account) {}
}
