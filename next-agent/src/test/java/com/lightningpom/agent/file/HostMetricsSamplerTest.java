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
