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

import java.util.function.Supplier;

/**
 * Runs a unit of work atomically. Kept as a port so the use cases stay free of a transaction
 * framework, and so a use case's atomicity is part of its contract rather than an annotation the
 * caller has to remember to add.
 *
 * <p>LightningPom shipped zero transaction boundaries across the whole server; multi-row writes were
 * individually committed, which is how a partially applied enrollment could survive.
 */
public interface UnitOfWork {

    <T> T run(Supplier<T> work);

    default void run(Runnable work) {
        run(() -> {
            work.run();
            return null;
        });
    }

    /**
     * The unit of work for a caller that has no transaction to offer: the work runs in the caller's own
     * thread with no boundary around it.
     *
     * <p>It exists for the shapes that predate the transaction boundary, and the warning is the point - a
     * multi-row write through this shape is not atomic, and the audit chain's integrity rests on the append
     * happening inside a transaction. It lives on the port rather than in a use case because a use-case
     * package is scanned for entry points that name their caller, and a fallback boundary has no caller to
     * name: it is the absence of one.
     */
    static UnitOfWork direct() {
        return new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                return work.get();
            }
        };
    }
}
