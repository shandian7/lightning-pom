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
package com.lightningpom.core.audit;

/**
 * An {@link AuditEvent} as stored, with its position in its service's chain.
 *
 * <p>The service is part of the entry rather than a property of the reader: a tenant trajectory is
 * made by laying several services' chains side by side, so each row has to say which chain it came
 * from. That is also what lets {@link AuditChain} pick the legacy hash for a pre-split row and the
 * service-aware hash for a new one.
 */
public record AuditChainEntry(long seq, String service, AuditEvent event, String hash, String prevHash) {

    /**
     * Backward-compatible form for a pre-split row. The four-argument shape predates the service
     * dimension; keeping it means every existing chain test still builds an entry that verifies with
     * the legacy hash.
     */
    public AuditChainEntry(long seq, AuditEvent event, String hash, String prevHash) {
        this(seq, AuditChain.LEGACY_SERVICE, event, hash, prevHash);
    }
}
