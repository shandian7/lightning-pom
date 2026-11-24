package com.lightningpom.agent.file;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.NodeMetrics;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HostMetricsSamplerTest {

    @Test
    void aSampleIsBoundedAndCarriesItsOwnTime(@TempDir Path dir) {
        Instant before = Instant.now();
        NodeMetrics metrics = new HostMetricsSampler(dir).sample();

        assertTrue(!metrics.sampledAt().isBefore(before.minus(Duration.ofSeconds(1))));
        assertTrue(metrics.cpuPercent() >= 0 && metrics.cpuPercent() <= 100);
        assertTrue(metrics.load1() >= 0 && metrics.load5() >= 0 && metrics.load15() >= 0);
        assertTrue(metrics.memoryUsedBytes() <= metrics.memoryTotalBytes());
        assertTrue(metrics.diskUsedBytes() <= metrics.diskTotalBytes());
        assertTrue(metrics.processCount() >= 0);
    }

    @Test
    void anUnreadableDirectoryStillProducesAZeroedDiskRatherThanAnException() {
        NodeMetrics metrics = new HostMetricsSampler(Path.of("/definitely/not/a/real/path")).sample();

        assertEquals(0, metrics.diskTotalBytes());
        assertEquals(0, metrics.diskUsedBytes());
    }
}
