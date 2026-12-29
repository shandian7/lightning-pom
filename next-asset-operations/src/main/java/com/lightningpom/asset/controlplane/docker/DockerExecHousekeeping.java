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
package com.lightningpom.asset.controlplane.docker;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.DockerExec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Session counting and retention pruning for {@link DockerExecRegistry}. */
final class DockerExecHousekeeping {

    private DockerExecHousekeeping() {}

    /**
     * Counts the sessions that can still grow, overall and for the tenant about to be charged one: index
     * 0 is the global count, index 1 the caller tenant's. One walk fills both, so the create path pays
     * one pass rather than two.
     */
    static int[] runningSessions(Map<UUID, DockerExecEntry> sessions, TenantId tenant) {
        int global = 0;
        int tenants = 0;
        for (DockerExecEntry entry : sessions.values()) {
            synchronized (entry) {
                if (entry.running) {
                    global++;
                    if (entry.tenant.equals(tenant)) {
                        tenants++;
                    }
                }
            }
        }
        return new int[] {global, tenants};
    }

    /**
     * Terminal entries age out an hour after they stopped moving. A running session is not pruned by
     * time, but it is not allowed to idle forever either: one whose client stopped polling (or vanished
     * without cancelling) is ended with {@code DockerExecRegistry.IDLE_CLOSED} and its handle closed on a thread of its
     * own, so the agent's exec slot comes back without anyone naming the session. The detached handles are
     * closed on those threads; PMD cannot follow the asynchronous close.
     */
    @SuppressWarnings("PMD.CloseResource")
    static void prune(Map<UUID, DockerExecEntry> sessions, Instant now) {
        Instant staleTerminal = now.minus(DockerExecRegistry.RETENTION);
        Instant idleRunning = now.minus(DockerExecRegistry.RUNNING_IDLE_LIMIT);
        List<DockerExec> abandoned = new ArrayList<>();
        sessions.entrySet().removeIf(entry -> {
            synchronized (entry.getValue()) {
                DockerExecEntry value = entry.getValue();
                if (value.running && value.updatedAt.isBefore(idleRunning)) {
                    value.running = false;
                    value.failed = DockerExecRegistry.IDLE_CLOSED;
                    value.updatedAt = now;
                    abandoned.add(value.handle);
                    value.handle = null;
                    return false;
                }
                return !value.running && value.updatedAt.isBefore(staleTerminal);
            }
        });
        for (DockerExec handle : abandoned) {
            // The reader-thread rule this class keeps: closing can wait on a socket, so it happens on
            // its own virtual thread, the same way append's slow-consumer close and cancel's close do.
            Thread.ofVirtual().name("docker-exec-idle-close").start(() -> DockerExecSupport.closeQuietly(handle));
        }
    }
}
