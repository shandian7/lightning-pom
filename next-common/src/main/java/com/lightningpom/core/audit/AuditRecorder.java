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

import com.lightningpom.core.TenantId;
import java.util.List;

/**
 * The only way anything writes an audit record: append. There is deliberately no update or delete
 * method here, and the storage layer refuses them as well.
 *
 * <p>Tenant is a required argument on every read, not an ambient lookup. That is the difference
 * between this and LightningPom, where isolation lived in optional overloads and a caller that forgot it
 * silently read every workspace.
 */
public interface AuditRecorder {

    void append(AuditEvent event);

    List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit);

    /**
     * Up to {@code limit} events older than {@code seq}, <b>newest first</b> — the same window read from the
     * other end.
     *
     * <p>It exists because {@link #chainAfter} can only walk a chain from the front, so "what just happened in
     * this tenant" costs a reader one page per event it had to skip. Every question an operator actually asks
     * is at the tail — who did I suspend, when, and is that the newest record there is.
     *
     * <p>Callers that want the last page pass {@link Long#MAX_VALUE}: the sequence numbers are allocated per
     * tenant by this store, so there is no need to read a head row first, and a caller that did read one would
     * be racing whatever is appending right now anyway.
     *
     * <p>The order is part of the contract, not a courtesy. A page read back-to-front verifies differently from
     * a page read front-to-back (see {@code AuditChain}'s predecessor argument), and a caller that sorts the
     * entries itself would be re-deriving which links it is allowed to check.
     */
    List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit);
}
