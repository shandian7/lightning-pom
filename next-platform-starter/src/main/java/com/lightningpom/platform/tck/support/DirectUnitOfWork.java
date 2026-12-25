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
package com.lightningpom.platform.tck.support;

import com.lightningpom.core.port.UnitOfWork;
import java.util.function.Supplier;

/**
 * Runs the work in the caller's thread with no transaction around it.
 *
 * <p>Tests that exercise code holding a {@link UnitOfWork} - a WebSocket handler, a reconciler - need a
 * unit of work only because the object under test takes one, not because the test asserts atomicity. A
 * facade is the honest fake there, and it lives in this bundle so the delivery and adapter modules share
 * one spelling instead of keeping a private copy each. The TCK jar is the only place a test-scope helper
 * can be shared without inventing a module for it.
 */
public final class DirectUnitOfWork implements UnitOfWork {

    public static final DirectUnitOfWork INSTANCE = new DirectUnitOfWork();

    private DirectUnitOfWork() {}

    @Override
    public <T> T run(Supplier<T> work) {
        return work.get();
    }
}
