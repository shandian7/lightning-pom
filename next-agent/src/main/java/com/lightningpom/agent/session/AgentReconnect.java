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
package com.lightningpom.agent.session;

import com.lightningpom.protocol.HelloAck;
import java.net.URI;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The reconnect loop around one dial. A rejection ends the loop - the control plane has answered, and retrying
 * would only repeat the refusal - while every other failure backs off and tries again; a notice sink is told once
 * the failures are no longer transient.
 */
final class AgentReconnect {

    private AgentReconnect() {}

    static HelloAck connect(
            URI endpoint,
            int maxAttempts,
            ReconnectPolicy policy,
            Consumer<String> warningSink,
            Consumer<String> recoverySink,
            Supplier<HelloAck> openOnce) {
        RuntimeException lastFailure = null;
        HandshakeFailureNotice notice =
                new HandshakeFailureNotice(endpoint, policy.ceiling(), warningSink, recoverySink);
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new IllegalStateException("interrupted while opening the agent session", lastFailure);
            }
            HelloAck ack;
            try {
                ack = openOnce.get();
            } catch (AgentSessionRejectedException rejected) {
                throw rejected;
            } catch (RuntimeException e) {
                lastFailure = e;
                if (attempt == maxAttempts) {
                    break;
                }
                Duration delay = policy.nextDelay();
                notice.failed(e, delay);
                sleep(delay);
                continue;
            }
            // Outside the guarded region on purpose: the catch means "retry", and a notice sink that throws
            // must not discard a session the control plane has already acknowledged.
            notice.succeeded();
            policy.resetOnSuccess();
            return ack;
        }
        throw new IllegalStateException("agent session failed to open after " + maxAttempts + " attempts", lastFailure);
    }

    private static void sleep(Duration delay) {
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted during reconnect backoff", e);
        }
    }
}
