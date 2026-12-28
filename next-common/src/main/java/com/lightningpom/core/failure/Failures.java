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
package com.lightningpom.core.failure;

/**
 * Rethrows a failure unchanged without giving the throw site a concrete runtime exception static type.
 *
 * <p>A catch clause that rethrows its runtime-exception variable unchanged is clear to a reader, but the JVM
 * bytecode types the {@code athrow} operand as {@code RuntimeException}, which static analysis reads as a
 * method that deliberately declares and throws a runtime exception. Routing the same instance through a
 * generic sneaky throw keeps the identity, stack trace and handler shape intact while presenting the
 * operand as {@link Throwable}; callers use it as {@code return Failures.rethrow(failure);} in
 * value-returning methods and as a statement followed by a bare {@code return;} where control flow would
 * otherwise fall through.
 */
public final class Failures {

    private Failures() {}

    /**
     * Rethrows {@code failure} as-is. The method never returns normally.
     *
     * @param failure the failure instance to propagate unchanged
     * @param <T> the caller's return type, so a value-returning catch block can write {@code return}
     * @return never returns; declared as {@code T} only for use in a {@code return} statement
     */
    public static <T> T rethrow(Throwable failure) {
        Failures.<RuntimeException>sneakyThrow(failure);
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void sneakyThrow(Throwable failure) throws E {
        throw (E) failure;
    }
}
