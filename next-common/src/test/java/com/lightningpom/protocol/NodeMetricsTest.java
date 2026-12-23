package com.lightningpom.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class NodeMetricsTest {

    @Test
    void aSampleCarriesTheHostNumbersAndItsTime() {
        NodeMetrics metrics =
                new NodeMetrics(Instant.parse("2026-11-16T12:00:00Z"), 12.5, 0.5, 0.4, 0.3, 1000, 250, 2000, 500, 42);

        assertEquals(12.5, metrics.cpuPercent());
        assertEquals(250, metrics.memoryUsedBytes());
        assertEquals(42, metrics.processCount());
    }

    @Test
    void impossiblenumbersAreRefusedAtTheWireEdge() {
        Instant at = Instant.now();
        assertThrows(IllegalArgumentException.class, () -> new NodeMetrics(at, 101, 0, 0, 0, 1, 0, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new NodeMetrics(at, 0, -1, 0, 0, 1, 0, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new NodeMetrics(at, 0, 0, 0, 0, 100, 101, 100, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new NodeMetrics(at, 0, 0, 0, 0, 100, 0, 100, 0, -1));
    }
}
