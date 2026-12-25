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
package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.DockerRejectedException.Reason;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One awaited answer on a live session: the timeout, the interrupt and the agent's own rejection translated the
 * same way for every list the docker and swarm gateways ask for.
 *
 * <p>The two lists differ in their frame and in what is abandoned on failure; the translation is the same
 * sentence, so it lives here once. A rejection the agent itself sent is handed back unchanged: "this machine is
 * not a manager" is the engine's answer, not a transport timeout.
 */
final class DockerAwait {

    private DockerAwait() {}

    static <T> T answer(
            AgentRecord agent, Object resource, CompletableFuture<T> future, long timeoutMillis, Runnable abandon) {
        try {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException _) {
            abandon.run();
            throw new DockerRejectedException(
                    Reason.TIMED_OUT,
                    "agent " + agent.name() + " did not answer the " + resource + " request within " + timeoutMillis
                            + "ms");
        } catch (InterruptedException _) {
            abandon.run();
            Thread.currentThread().interrupt();
            throw new DockerRejectedException(Reason.TIMED_OUT, "interrupted while waiting for agent " + agent.name());
        } catch (ExecutionException e) {
            abandon.run();
            if (e.getCause() instanceof DockerRejectedException rejected) {
                throw rejected;
            }
            throw new DockerRejectedException(
                    Reason.FAILED, "agent " + agent.name() + " failed the " + resource + " request");
        }
    }

    /**
     * The answer's own shape check: the resource the agent answered must be the one asked, and every row must
     * cast to the caller's element type. Both are the agent answering a different question, not a transport
     * failure, and both are reported as such before any row reaches the caller.
     */
    static <T> List<T> cast(AgentRecord agent, Object resource, Object answered, List<?> items, Class<T> element) {
        if (answered != resource) {
            throw new DockerRejectedException(
                    Reason.FAILED,
                    "agent " + agent.name() + " answered " + answered + " while " + resource + " was asked");
        }
        try {
            return items.stream().map(element::cast).toList();
        } catch (ClassCastException _) {
            throw new DockerRejectedException(
                    Reason.FAILED, "agent " + agent.name() + " answered a " + resource + " list of the wrong shape");
        }
    }
}
