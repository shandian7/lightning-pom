package com.lightningpom.asset.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceRuntimeReport;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ServiceSessionMirrorTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();

    @Test
    void bothHooksRunOnTheExecutorAndNothingReachesTheReaderThread() {
        List<String> calls = new ArrayList<>();
        ServiceSessionMirror mirror = new ServiceSessionMirror(
                (tenant, agentId) -> calls.add("reconcile " + tenant + " " + agentId),
                (tenant, report) -> calls.add("report " + report.serviceId()),
                Runnable::run);

        ServiceRuntimeReport report = report();
        mirror.authenticated(TENANT, AGENT);
        mirror.runtimeReport(TENANT, report);

        assertEquals(2, calls.size());
        assertEquals("reconcile " + TENANT + " " + AGENT, calls.getFirst());
        assertEquals("report " + report.serviceId(), calls.getLast());
    }

    @Test
    void aFailingHookIsLoggedInsteadOfBreakingTheSession() {
        ServiceSessionMirror mirror = new ServiceSessionMirror(
                (tenant, agentId) -> {
                    throw new IllegalStateException("the snapshot is half-delivered");
                },
                (tenant, report) -> {
                    throw new IllegalStateException("the mirror write failed");
                },
                Runnable::run);

        assertDoesNotThrow(() -> mirror.authenticated(TENANT, AGENT));
        assertDoesNotThrow(() -> mirror.runtimeReport(TENANT, report()));
        assertDoesNotThrow(mirror::close);
    }

    private static ServiceRuntimeReport report() {
        return new ServiceRuntimeReport(
                UUID.randomUUID().toString(),
                AGENT.toString(),
                ServiceDesiredState.RUNNING,
                ServiceActualState.RUNNING,
                42L,
                null,
                0,
                List.of(),
                null,
                Instant.now().toEpochMilli(),
                1);
    }
}
