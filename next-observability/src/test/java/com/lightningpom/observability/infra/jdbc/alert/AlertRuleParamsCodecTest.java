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
