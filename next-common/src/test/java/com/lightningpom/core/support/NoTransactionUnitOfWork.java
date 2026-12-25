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
package com.lightningpom.core.support;

import com.lightningpom.core.port.UnitOfWork;
import java.util.function.Supplier;

/**
 * Runs the work in the caller's thread with no transaction around it: the facade a use case test needs when
 * the class under test holds a {@link UnitOfWork} but the test asserts nothing about atomicity.
 *
 * <p>It sits in core's own test tree rather than in {@code next-core-tck}, and that is not an accident of
 * history: the TCK bundle compiles against {@code next-core}, so a test-scope dependency in this direction
 * would be a reactor cycle. The TCK bundle therefore keeps its own spelling of the same facade for the
 * adapters and deliveries, deliberately under a different simple name: two source files called
 * {@code DirectUnitOfWork} would be an ambiguous-class pair that every document citation has to
 * path-qualify (the inventory in {@code next-archtests} counts those pairs), and nothing is gained by
 * making the two modules' support classes share a name when they cannot share a class.
 */
public final class NoTransactionUnitOfWork implements UnitOfWork {

    public static final NoTransactionUnitOfWork INSTANCE = new NoTransactionUnitOfWork();

    private NoTransactionUnitOfWork() {}

    @Override
    public <T> T run(Supplier<T> work) {
        return work.get();
    }
}
