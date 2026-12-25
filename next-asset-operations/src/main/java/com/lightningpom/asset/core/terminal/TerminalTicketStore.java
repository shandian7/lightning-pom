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
package com.lightningpom.asset.core.terminal;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The one-time ticket a terminal WebSocket presents.
 *
 * <p>{@link #consume} is the whole single-use promise: it returns the row to exactly one caller and never
 * again. A ticket that is expired, already consumed, or never existed is the same empty answer, because the
 * browser cannot act on the difference and the operator should not learn which one they held.
 */
public interface TerminalTicketStore {

    void create(TerminalTicket ticket);

    Optional<TerminalTicket> consume(String tokenDigest, Instant now);

    /**
     * How many unconsumed, unexpired tickets one account holds in this tenant.
     *
     * <p>The issuing use case caps outstanding tickets with this number instead of the instance-local terminal
     * registry, so the limit holds across control-plane instances: a browser that opens one tab per request
     * cannot leave an unbounded pile of live digests behind. The default reports nothing, which keeps the
     * in-memory doubles of tests that predate the cap working; the JDBC store is the production answer.
     */
    default long liveCount(TenantId tenant, String userId, Instant now) {
        return 0;
    }

    /**
     * Drops every unconsumed ticket for one asset. The WebSocket handshake re-checks that the asset still
     * exists before opening a shell, so an orphan ticket cannot become a session, but leaving the rows behind
     * keeps a deleted asset's digests live until their own expiry. The asset's delete clears them with the row.
     */
    default void deleteForAsset(TenantId tenant, UUID assetId) {}
}
