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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.DockerExec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The mutable half; every field is guarded by this object's monitor. */
final class DockerExecEntry {

    final UUID id;
    final TenantId tenant;
    final AgentId agent;
    final String containerId;
    final List<DockerExecRegistry.Chunk> chunks = new ArrayList<>();
    long seq;
    long bytes;
    Integer exitCode;
    String failed;
    boolean running = true;
    Instant updatedAt;
    DockerExec handle;

    DockerExecEntry(UUID id, TenantId tenant, AgentId agent, String containerId, Instant now) {
        this.id = id;
        this.tenant = tenant;
        this.agent = agent;
        this.containerId = containerId;
        this.updatedAt = now;
    }

    boolean matches(TenantId tenant, AgentId agent, String containerId) {
        return this.tenant.equals(tenant) && this.agent.equals(agent) && this.containerId.equals(containerId);
    }
}
