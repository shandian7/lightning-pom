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

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The answers one session is waiting for, keyed by the request the agent was asked.
 *
 * <p>Every request/response frame pair on this socket has the same lifecycle: stage a future before the frame
 * goes out, abandon it when the caller gives up, deliver the answer when it arrives, fail it when the agent
 * refuses, and fail all of them when the session ends. That lifecycle is written once here rather than once
 * per frame family, so a new family cannot get the "answer for a request nobody staged" case wrong.
 *
 * <p>An answer for an id nobody is waiting for is dropped, not an error: the caller may have timed out and
 * abandoned its wait, and the agent's late answer is then a fact about a conversation that already ended.
 */
final class PendingAnswers<T> {

    private final Map<String, CompletableFuture<T>> waiting = new ConcurrentHashMap<>();

    CompletableFuture<T> stage(String requestId) {
        CompletableFuture<T> future = new CompletableFuture<>();
        waiting.put(requestId, future);
        return future;
    }

    void abandon(String requestId) {
        waiting.remove(requestId);
    }

    void deliver(String requestId, T answer) {
        CompletableFuture<T> waiter = waiting.remove(requestId);
        if (waiter != null) {
            waiter.complete(answer);
        }
    }

    void fail(String requestId, Throwable failure) {
        CompletableFuture<T> waiter = waiting.remove(requestId);
        if (waiter != null) {
            waiter.completeExceptionally(failure);
        }
    }

    /**
     * Ends every wait with the same failure. A session that closed cannot carry the frame that would complete
     * any of them, so leaving them parked would report "the machine is slow" for a machine that is gone.
     */
    void failAll(Throwable failure) {
        waiting.values().forEach(waiter -> waiter.completeExceptionally(failure));
        waiting.clear();
    }
}
