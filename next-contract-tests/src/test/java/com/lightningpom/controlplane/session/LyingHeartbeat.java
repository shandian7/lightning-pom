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
import com.lightningpom.gateway.controlplane.session.AgentSession;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import java.util.List;

/**
 * Hands a session a running-command report the agent did not send, so a lost result can be provoked.
 *
 * <p>It exists for one class of evidence the production path cannot produce. The agent
 * unregisters a command only after its result has been handed to the transport, so a real agent that reports
 * itself idle while the platform still awaits that command's answer is precisely the case where the result
 * went missing — and the only way to make the result go missing is to break the socket, which is a different
 * path with a different answer. Everything else here is real: a real enrolled agent, a real child process on
 * it, a real parked dispatch. Only the report is dishonest.
 *
 * <p>It sits in this package for the reason {@link RawTransferFrames} does: {@link AgentSession#reconcile} is
 * package-private on purpose, because reading a peer's liveness report belongs to the message pump. A test
 * that needs to misbehave should misbehave through a named seam it can see rather than widening that method.
 * The honest wire path is driven by the same suite's own heartbeat tests.
 */
public final class LyingHeartbeat {

    private LyingHeartbeat() {}

    /** Reports {@code running} as if the agent had sent it, and returns the ids the platform gave up on. */
    public static List<String> report(AgentSessionHandler handler, AgentId agent, List<String> running) {
        AgentSession session = handler.sessionFor(agent)
                .filter(AgentSession::isAuthenticated)
                .orElseThrow(() -> new AssertionError("agent " + agent + " has no authenticated session"));
        return session.reconcile(running);
    }
}
