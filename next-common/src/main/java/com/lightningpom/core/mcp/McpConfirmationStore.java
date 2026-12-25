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
package com.lightningpom.core.mcp;

import java.time.Instant;

/**
 * The single-use memory behind a confirmation token.
 *
 * <p>A signed token can be verified anywhere and any time before it expires, which is exactly what makes it
 * replayable: the second presentation is indistinguishable from the first. The signature proves the token was
 * issued; only storage can prove it has not been spent. This port is that storage, and the two operations are
 * deliberately one insert and one conditional delete rather than a read-then-write - the delete's row count is
 * the answer, so two confirmations racing on one token cannot both win.
 *
 * <p>The record is keyed by the token's own random id, not by tenant or client: the id is unguessable and the
 * signed payload already binds the tenant, client, tool and arguments. Rows expire with the token, and expired
 * rows are swept when the next token is issued rather than by a scheduler that would need its own lease.
 */
public interface McpConfirmationStore {

    /**
     * Remembers a freshly issued token id until it expires.
     *
     * @param now the caller's clock, used to sweep expired rows so cleanup keeps the same notion of time as
     *     the confirmation it is issuing
     * @return false when the id is somehow already recorded, which would make the new token ambiguous - the
     *     caller refuses rather than issue a token that could spend somebody else's confirmation
     */
    boolean remember(String tokenId, Instant expiresAt, Instant now);

    /**
     * Spends a token id, accepting it exactly once.
     *
     * @return true when this call was the one that consumed an unexpired record; false when the id is unknown
     *     or expired, either of which means "this confirmation has already been used or never existed"
     */
    boolean consume(String tokenId, Instant now);
}
