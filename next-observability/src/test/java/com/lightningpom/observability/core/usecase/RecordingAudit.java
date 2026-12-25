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
package com.lightningpom.observability.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The chain as a list, for the tests that assert what was recorded rather than how it is hashed.
 *
 * <p>Public because the identity and transfer suites use it too: each of them carried a package-private copy
 * of append-and-empty-chain, which meant a test that only wanted "which actions did this decision append"
 * had its own twenty-line fake. The chain reads return nothing on purpose - a suite that asserts chain order
 * serves entries through its own fake - so an accidental read is an empty page rather than a plausible one
 * that hides the mistake.
 */
public final class RecordingAudit implements AuditRecorder {

    /** Concurrent because a use case may append from a virtual thread while the test reads. */
    public final List<AuditEvent> events = new CopyOnWriteArrayList<>();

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

    /** The actions in append order — the shape most of these tests assert. */
    public List<String> actions() {
        return events.stream().map(AuditEvent::action).toList();
    }

    /**
     * The first event for {@code action}. The failure names every action that <em>was</em> appended, because
     * "the decision signed the wrong thing" and "the decision signed nothing" are different bugs and the
     * message has to say which one happened.
     */
    public AuditEvent byAction(String action) {
        return events.stream()
                .filter(event -> event.action().equals(action))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no chain row with action " + action + " in "
                        + events.stream().map(AuditEvent::action).toList()));
    }
}
