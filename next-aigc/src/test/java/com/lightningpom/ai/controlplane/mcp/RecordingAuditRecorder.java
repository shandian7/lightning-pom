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
package com.lightningpom.ai.controlplane.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import java.util.ArrayList;
import java.util.List;

/** The audit trail a test watches, and the store the service writes through. */
public final class RecordingAuditRecorder implements AuditRecorder {

    private final List<AuditEvent> events = new ArrayList<>();
    public final InMemoryMcpServerStore store = new InMemoryMcpServerStore();

    @Override
    public void append(AuditEvent event) {
        events.add(event);
    }

    @Override
    public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
        return List.of();
    }

    @Override
    public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
        return List.of();
    }
}
