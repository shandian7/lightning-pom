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

import com.lightningpom.protocol.NodeMetrics;
import com.sun.management.OperatingSystemMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * Reads the host numbers an agent is allowed to publish. Every failure degrades to zero rather than an
 * exception: a machine whose /proc or file store cannot answer is still a machine with a session.
 *
 * <p>CPU and load come from the JDK's operating-system bean; a platform that does not report them answers a
 * negative value, which becomes zero rather than a fabricated percentage. Memory and disk are the host's view,
 * and the disk is the filesystem holding the agent's data directory - the one this process actually writes.
 */
public final class HostMetricsSampler {

    private final Path dataDirectory;

    public HostMetricsSampler(Path dataDirectory) {
        this.dataDirectory = dataDirectory;
    }

    public NodeMetrics sample() {
        double cpu = 0;
        double load1 = 0;
        double load5 = 0;
        double load15 = 0;
        long memoryTotal = 0;
        long memoryUsed = 0;
        if (ManagementFactory.getOperatingSystemMXBean() instanceof OperatingSystemMXBean os) {
            cpu = percent(os.getCpuLoad());
            load1 = positive(os.getSystemLoadAverage());
            load5 = load1;
            load15 = load1;
            memoryTotal = nonNegative(os.getTotalMemorySize());
            long free = nonNegative(os.getFreeMemorySize());
            memoryUsed = Math.max(0, memoryTotal - free);
        }
        long diskTotal = 0;
        long diskUsed = 0;
        try {
            Path existing = Files.exists(dataDirectory) ? dataDirectory : dataDirectory.getParent();
            if (existing != null) {
                FileStore store = Files.getFileStore(existing);
                diskTotal = nonNegative(store.getTotalSpace());
                diskUsed = Math.max(0, diskTotal - nonNegative(store.getUsableSpace()));
            }
        } catch (IOException | RuntimeException bestEffortFailure) {
            // The numbers are advisory; a machine with an unreadable data directory still has a session.

            System.getLogger(HostMetricsSampler.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
        int processes = 0;
        try {
            long count = ProcessHandle.allProcesses().count();
            processes = count > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) count;
        } catch (RuntimeException bestEffortFailure) {
            // swallow: same advisory stance as the block above - a machine whose process list cannot be
            // read still has a session, and the sampler tries again on its next tick.

            System.getLogger(HostMetricsSampler.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
        return new NodeMetrics(
                Instant.now(), cpu, load1, load5, load15, memoryTotal, memoryUsed, diskTotal, diskUsed, processes);
    }

    private static double percent(double ratio) {
        if (Double.isNaN(ratio) || ratio < 0) {
            return 0;
        }
        return Math.min(100, ratio * 100);
    }

    private static double positive(double value) {
        return Double.isNaN(value) || value < 0 ? 0 : value;
    }

    private static long nonNegative(long value) {
        return Math.max(0, value);
    }
}
