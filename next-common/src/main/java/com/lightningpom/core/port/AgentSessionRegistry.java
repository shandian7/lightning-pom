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
package com.lightningpom.core.port;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** The authoritative owner and generation of each agent websocket. */
public interface AgentSessionRegistry {

    enum SessionState {
        PENDING,
        ACTIVE,
        REVOKED,
        CLOSED
    }

    record Route(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long generation,
            long revocationEpoch,
            SessionState state,
            Instant leaseUntil) {}

    record Registration(Route route, Optional<Route> previous) {}

    String ownerInstanceId();

    Optional<Registration> registerPending(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long revocationEpoch,
            Instant now,
            Duration lease);

    boolean activate(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long generation,
            long revocationEpoch,
            Instant seenAt,
            String version,
            boolean runningCommandsAdvertised,
            Instant leaseUntil);

    boolean heartbeat(
            TenantId tenant,
            AgentId agent,
            String sessionId,
            String ownerInstanceId,
            long generation,
            long revocationEpoch,
            Instant seenAt,
            Instant leaseUntil);

    Optional<Route> findActive(TenantId tenant, AgentId agent, Instant now);

    void close(TenantId tenant, AgentId agent, String sessionId, String ownerInstanceId, long generation);

    void revoked(TenantId tenant, AgentId agent, String reason, Instant now);
}
