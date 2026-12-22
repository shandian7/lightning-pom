package com.lightningpom.asset.controlplane.terminal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TerminalRegistryTest {

    private final TenantId tenant = TenantId.STANDALONE;
    private final TenantId other = new TenantId(UUID.randomUUID());

    @Test
    void thePerUserLimitIsEnforcedAndReleased() {
        TerminalRegistry registry = new TerminalRegistry(2, 8);

        assertTrue(registry.acquire(tenant, "u-1"));
        assertTrue(registry.acquire(tenant, "u-1"));
        assertFalse(registry.hasRoom(tenant, "u-1"));
        assertFalse(registry.acquire(tenant, "u-1"));

        registry.release(tenant, "u-1");
        assertTrue(registry.hasRoom(tenant, "u-1"));
    }

    @Test
    void thePerTenantLimitIsSharedAcrossUsers() {
        TerminalRegistry registry = new TerminalRegistry(2, 3);

        assertTrue(registry.acquire(tenant, "u-1"));
        assertTrue(registry.acquire(tenant, "u-2"));
        assertTrue(registry.acquire(tenant, "u-3"));
        assertFalse(registry.acquire(tenant, "u-4"));
        assertTrue(registry.acquire(other, "u-4"), "another tenant has its own budget");
    }

    @Test
    void releasingMoreThanWasAcquiredDoesNotGoNegative() {
        TerminalRegistry registry = new TerminalRegistry(1, 1);

        registry.release(tenant, "u-1");
        registry.release(tenant, "u-1");
        assertTrue(registry.acquire(tenant, "u-1"));
        assertFalse(registry.acquire(tenant, "u-1"));
    }
}
