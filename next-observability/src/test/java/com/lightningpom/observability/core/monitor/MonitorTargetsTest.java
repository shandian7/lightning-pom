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
package com.lightningpom.observability.core.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Per-kind target validation: acceptance B2 demands a save with a bad target is refused with a clear reason. */
class MonitorTargetsTest {

    private static final String AGENT_ID = "3f0e2c4a-9b7d-4c1e-8a2f-5d6b7c8d9e0f";
    private static final String SERVICE_ID = "7b2e9f1a-1c3d-4e5f-8a6b-9c0d1e2f3a4b";

    @Test
    void httpAcceptsOnlyCompleteHttpUrlsAndDropsParams() {
        MonitorTargets.Spec spec =
                MonitorTargets.normalize(MonitorKind.HTTP, "  https://example.com/health  ", "CPU", 5);
        assertEquals("https://example.com/health", spec.target());
        assertNull(spec.metric());
        assertNull(spec.threshold());

        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.HTTP, "example.com", null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.HTTP, "ftp://example.com", null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.HTTP, "https://", null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.HTTP, "https://exa mple.com", null, null));
    }

    @Test
    void sslAndPortRequireHostColonPortAndSslRequiresDays() {
        MonitorTargets.Spec ssl = MonitorTargets.normalize(MonitorKind.SSL, "example.com:443", null, 14);
        assertEquals("example.com:443", ssl.target());
        assertEquals(14, ssl.threshold());

        assertEquals(
                "10.0.0.5:8080",
                MonitorTargets.normalize(MonitorKind.PORT, "10.0.0.5:8080", null, null)
                        .target());
        assertEquals(
                "[2001:db8::1]:443",
                MonitorTargets.normalize(MonitorKind.PORT, "[2001:db8::1]:443", null, null)
                        .target());

        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.SSL, "https://example.com", null, 14));
        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.SSL, "example.com", null, 14));
        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.SSL, "example.com:0", null, 14));
        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.SSL, "example.com:70000", null, 14));
        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.SSL, "example.com:443", null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.SSL, "example.com:443", null, 366));
        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.PORT, "host:port", null, null));
    }

    @Test
    void nodeThresholdNeedsAgentUuidMetricAndPercent() {
        MonitorTargets.Spec spec = MonitorTargets.normalize(MonitorKind.NODE_THRESHOLD, AGENT_ID, " memory ", 80);
        assertEquals(AGENT_ID, spec.target());
        assertEquals("MEMORY", spec.metric());
        assertEquals(80, spec.threshold());

        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.NODE_THRESHOLD, "agent-1", "CPU", 80));
        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.NODE_THRESHOLD, AGENT_ID, "LOAD", 80));
        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.NODE_THRESHOLD, AGENT_ID, null, 80));
        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.NODE_THRESHOLD, AGENT_ID, "CPU", 101));
        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.NODE_THRESHOLD, AGENT_ID, "CPU", 0));
    }

    @Test
    void serviceStatusNeedsServiceUuidAndNothingElse() {
        MonitorTargets.Spec spec = MonitorTargets.normalize(MonitorKind.SERVICE_STATUS, SERVICE_ID, "CPU", 50);
        assertEquals(SERVICE_ID, spec.target());
        assertNull(spec.metric());
        assertNull(spec.threshold());

        assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.SERVICE_STATUS, "svc", null, null));
        assertThrows(IllegalArgumentException.class, () -> MonitorTargets.normalize(null, "x", null, null));
        assertThrows(IllegalArgumentException.class, () -> MonitorTargets.normalize(MonitorKind.HTTP, " ", null, null));
    }

    @Test
    void everyRefusalCarriesAReadableChineseReason() {
        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> MonitorTargets.normalize(MonitorKind.PORT, "no-port-here", null, null));
        assertTrue(refused.getMessage().contains("主机:端口"), refused.getMessage());
        assertTrue(refused.getMessage().matches(".*[\\u4e00-\\u9fff].*"), refused.getMessage());
    }
}
