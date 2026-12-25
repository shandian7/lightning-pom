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
package com.lightningpom.pipeline.core.enroll;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class EnrollmentCodeTest {

    private final Instant now = Instant.parse("2026-11-01T00:00:00Z");

    @Test
    void correctSecretWithinTtlRedeems() {
        EnrollmentCode code = EnrollmentCode.issue(TenantId.STANDALONE, Duration.ofMinutes(5), now);

        assertTrue(code.matches(code.secret(), now.plusSeconds(299)));
    }

    @Test
    void expiredCodeIsRefusedEvenWithTheRightSecret() {
        EnrollmentCode code = EnrollmentCode.issue(TenantId.STANDALONE, Duration.ofMinutes(5), now);

        assertFalse(code.matches(code.secret(), now.plusSeconds(301)));
        assertFalse(code.redeems(now.plusSeconds(301)));
    }

    @Test
    void wrongSecretIsRefused() {
        EnrollmentCode code = EnrollmentCode.issue(TenantId.STANDALONE, Duration.ofMinutes(5), now);

        assertFalse(code.matches("not-the-code", now));
        assertFalse(code.matches(null, now));
        assertFalse(code.matches(code.secret().substring(1), now));
    }

    @Test
    void onlyTheDigestIsExposable() {
        EnrollmentCode code = EnrollmentCode.issue(TenantId.STANDALONE, Duration.ofMinutes(5), now);

        assertNotEquals(code.secret(), code.digest());
        assertFalse(code.toString().contains(code.secret()));
        assertTrue(code.toString().contains("redacted"));
        assertEquals(64, code.digest().length());
        assertEquals(code.digest(), code.digest());
    }

    @Test
    void issuedCodesAreDistinct() {
        assertNotEquals(
                EnrollmentCode.issue(TenantId.STANDALONE, Duration.ofMinutes(5), now)
                        .digest(),
                EnrollmentCode.issue(TenantId.STANDALONE, Duration.ofMinutes(5), now)
                        .digest());
    }
}
