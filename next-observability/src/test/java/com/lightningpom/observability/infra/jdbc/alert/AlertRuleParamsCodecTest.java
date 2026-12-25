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
package com.lightningpom.observability.infra.jdbc.alert;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.observability.core.alert.AlertRuleParams;
import com.lightningpom.observability.core.alert.AlertRuleType;
import org.junit.jupiter.api.Test;

class AlertRuleParamsCodecTest {

    @Test
    void everyRuleTypeRoundTripsThroughTheColumnShape() {
        assertRoundTrip(new AlertRuleParams.AgentStale(15));
        assertRoundTrip(new AlertRuleParams.TransferStalled(30));
        assertRoundTrip(new AlertRuleParams.TransferFailed(60));
        assertRoundTrip(new AlertRuleParams.BuildFailed(120, 3));
        assertRoundTrip(new AlertRuleParams.ReleaseFailed(240));
        assertRoundTrip(new AlertRuleParams.AgentResource(80, 85, 90, 4));
        assertRoundTrip(new AlertRuleParams.ServiceFailed());
    }

    @Test
    void aMalformedOrOutOfBoundsColumnFailsClosed() {
        assertThrows(
                IllegalStateException.class,
                () -> AlertRuleParamsCodec.decode(AlertRuleType.AGENT_STALE, "staleMinutes=15;extra=1"));
        assertThrows(
                IllegalStateException.class,
                () -> AlertRuleParamsCodec.decode(AlertRuleType.BUILD_FAILED, "windowMinutes=60"));
        assertThrows(
                IllegalStateException.class,
                () -> AlertRuleParamsCodec.decode(AlertRuleType.AGENT_STALE, "staleMinutes=lots"));
        assertThrows(
                IllegalStateException.class,
                () -> AlertRuleParamsCodec.decode(AlertRuleType.AGENT_STALE, "staleMinutes=0"));
        assertThrows(
                IllegalStateException.class,
                () -> AlertRuleParamsCodec.decode(AlertRuleType.SERVICE_FAILED, "windowMinutes=60"));
    }

    private static void assertRoundTrip(AlertRuleParams params) {
        assertEquals(params, AlertRuleParamsCodec.decode(params.type(), AlertRuleParamsCodec.encode(params)));
    }
}
