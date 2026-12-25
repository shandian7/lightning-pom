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
package com.lightningpom.controlplane.session;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.protocol.ServiceRuntimeReport;

/**
 * The service-domain hooks the session handler calls. Kept as an injectable listener with a no-op default
 * so the handshake path stays constructible without the service use cases (the way {@code MetricHistoryStore}
 * has a disabled default): a deployment wires the real listener, and a test that never sets it simply does not
 * reconcile or mirror. {@link #authenticated} must not block the socket reader — re-delivering definitions waits
 * for acks, so the real implementation runs that work off the reader thread.
 */
public interface ServiceSessionListener {

    /** The session proved who it is; catch the agent's definitions up with the control plane's truth. */
    void authenticated(TenantId tenant, AgentId agentId);

    /** One unsolicited runtime report; mirror it into the read face. */
    void runtimeReport(TenantId tenant, ServiceRuntimeReport report);

    static ServiceSessionListener disabled() {
        return new ServiceSessionListener() {
            @Override
            public void authenticated(TenantId tenant, AgentId agentId) {}

            @Override
            public void runtimeReport(TenantId tenant, ServiceRuntimeReport report) {}
        };
    }
}
