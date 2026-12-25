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

import com.lightningpom.core.agent.AgentRecord;

/**
 * How the control plane gives up on a transfer it started.
 *
 * <p>Deliberately not a method on {@link FilePushGateway} or {@link FilePullGateway}: a transfer id is unique
 * on its own, the party that cancels knows which direction it means without saying it, and duplicating the
 * operation on two ports would give the two directions two chances to drift.
 *
 * <p>This stops the transfer, it does not undo it. A push that was cancelled after its last block may still
 * have published the file — the agent publishes as soon as the bytes are whole, and a cancel that arrives one
 * frame later is a very late piece of news. What a cancel guarantees is the opposite of a resume: the
 * partial is deleted, so the transfer cannot come back.
 */
public interface FileTransferControl {

    /**
     * Wakes whoever is driving the transfer here and tells the peer to stop and forget.
     *
     * <p>{@code false} is the ordinary cluster answer, not an error: this instance holds no session for that
     * agent, or holds one that is not driving that transfer, which usually means a sibling instance is. The
     * caller's own record of the decision is what the driver reads, so the instruction is not lost by landing
     * on the wrong machine — see {@link TransferLedger#requestCancel}. Returning false instead of throwing is
     * what keeps "not this instance" from being reported to an operator as "no such transfer".
     *
     * @return true when this instance both woke its own driver and told the peer
     * @throws AgentUnreachableException when the agent holds a session here and that session died
     */
    boolean cancel(AgentRecord agent, String transferId, String reason);
}
