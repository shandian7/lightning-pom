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
package com.lightningpom.platform.controlplane.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The request-bound source address: one printable token, scoped to the call it wraps. */
class AuditSourceAddressTest {

    @Test
    void sanitisedAddressIsOnePrintableToken() {
        assertEquals("203.0.113.9", AuditSourceAddress.sanitize(" 203.0.113.9\n"));
        assertEquals("0:0:0:0:0:0:0:1", AuditSourceAddress.sanitize("0:0:0:0:0:0:0:1"));
        assertEquals("", AuditSourceAddress.sanitize(" \t\r\n"));
        assertEquals("", AuditSourceAddress.sanitize(null));
    }

    @Test
    void bindingIsScopedToTheCallAndNeverLeaksOut() throws Exception {
        assertTrue(AuditSourceAddress.current().isEmpty());
        String inside = AuditSourceAddress.callChecked(
                "198.51.100.4", () -> AuditSourceAddress.current().orElse(""));
        assertEquals("198.51.100.4", inside);
        assertTrue(AuditSourceAddress.current().isEmpty());

        String blankBound =
                AuditSourceAddress.call("", () -> AuditSourceAddress.current().orElse("none"));
        assertEquals("none", blankBound);
    }

    @Test
    void checkedFailurePropagatesUnchanged() {
        Exception thrown = assertThrows(
                Exception.class,
                () -> AuditSourceAddress.callChecked("198.51.100.4", () -> {
                    throw new java.io.IOException("boom");
                }));
        assertEquals("boom", thrown.getMessage());
    }
}
