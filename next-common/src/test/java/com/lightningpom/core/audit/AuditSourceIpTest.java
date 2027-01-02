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
package com.lightningpom.core.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The source address read out of a detail: either recorded key, never a guess from a free-form value. */
class AuditSourceIpTest {

    @Test
    void readsTheAddressFromEitherRecordedKey() {
        assertEquals(Optional.of("203.0.113.9"), AuditSourceIp.fromDetail("source=203.0.113.9 roles=[OWNER]"));
        assertEquals(Optional.of("2001:db8::1"), AuditSourceIp.fromDetail("clientIp=2001:db8::1 action=docker.exec"));
        assertEquals(Optional.empty(), AuditSourceIp.fromDetail("name=demo result=created"));
        assertEquals(Optional.empty(), AuditSourceIp.fromDetail(""));
        assertEquals(Optional.empty(), AuditSourceIp.fromDetail(null));
        assertEquals(Optional.empty(), AuditSourceIp.fromDetail("source= roles=[OWNER]"));
    }
}
