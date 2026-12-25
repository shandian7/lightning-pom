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
package com.lightningpom.audit.controlplane.audit;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditAnchor;
import com.lightningpom.core.audit.AuditAnchorSink;
import java.util.Optional;

/**
 * The sink for a deployment that has not put its anchors anywhere yet.
 *
 * <p>Anchoring is off unless {@code lightningpom.audit.anchor-directory} names a directory, and that default is
 * deliberate: writing witnesses beside a database nobody asked to watch is the kind of silent state change that
 * surprises an operator during an upgrade. What it must not do is pretend. {@link #enabled()} answers no, the
 * scheduler says so once per start, and {@code AuditAnchorKeeper.verify} reports "no anchor has been published"
 * rather than an intact chain it never compared.
 */
public final class DisabledAuditAnchorSink implements AuditAnchorSink {

    @Override
    public boolean enabled() {
        return false;
    }

    @Override
    public void publish(AuditAnchor anchor) {
        throw new IllegalStateException("no audit anchor directory is configured; set"
                + " lightningpom.audit.anchor-directory (LIGHTNINGPOM_AUDIT_ANCHOR_DIRECTORY) to enable anchoring");
    }

    @Override
    public Optional<AuditAnchor> latest(TenantId tenant) {
        return Optional.empty();
    }
}
