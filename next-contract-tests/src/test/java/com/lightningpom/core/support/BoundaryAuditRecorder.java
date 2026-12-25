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
package com.lightningpom.core.support;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.UnitOfWork;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The chain writer that only accepts an event written inside a transaction.
 *
 * <p>The chain spends a sequence number and writes the head hash in one transaction, so an append made
 * outside one can leave the number advanced without the hash that number promises - a break that no
 * reader can tell from a tamper. This recorder makes that shape visible: an append outside the boundary
 * is an assertion failure rather than a silent event, so a use case that books its line without a
 * boundary cannot pass a test by accident.
 */
public final class BoundaryAuditRecorder implements AuditRecorder {

    private final List<AuditEvent> events = new ArrayList<>();
    private boolean insideBoundary;

    /**
     * The unit of work whose {@code run} opens the boundary this recorder accepts an append in.
     *
     * <p>It is a facade rather than a transaction: what the test needs to know is whether the append
     * happened inside the call, and the production boundary answers that by not answering it at all.
     */
    public UnitOfWork unitOfWork() {
        return new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                insideBoundary = true;
                try {
                    return work.get();
                } finally {
                    insideBoundary = false;
                }
            }
        };
    }

    @Override
    public void append(AuditEvent event) {
        if (!insideBoundary) {
            throw new AssertionError("the audit append happened outside the transaction boundary");
        }
        events.add(event);
    }

    /** The events written inside a boundary, in the order they were appended. */
    public List<AuditEvent> events() {
        return List.copyOf(events);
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
