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

/**
 * Best-effort helpers for cleanup paths that must not fail the work they are cleaning up after.
 *
 * <p>Resource closes and cancellation hooks used to end in a bare empty catch with only a comment explaining
 * why. That kept the main path alive but made a real failure indistinguishable from the expected race.
 * Routing them through here keeps the same control flow while recording the failure at WARNING with the
 * action that failed, so an operator can find it without reading the catch block.
 */
public final class BestEffort {

    private static final System.Logger LOG = System.getLogger(BestEffort.class.getName());

    private BestEffort() {}

    /**
     * Closes {@code resource} and logs any failure instead of propagating it.
     *
     * @param resource the resource to close; {@code null} is a no-op
     * @param what     a short description of what is being closed, for the warning line
     */
    public static void close(AutoCloseable resource, String what) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Exception failure) {
            LOG.log(System.Logger.Level.WARNING, "best-effort close failed: " + what, failure);
        }
    }

    /**
     * Runs {@code action} and logs any failure instead of propagating it.
     *
     * @param what   a short description of the action, for the warning line
     * @param action the action to run
     */
    public static <E extends Exception> void run(String what, ThrowingAction<E> action) {
        try {
            action.run();
        } catch (Exception failure) {
            LOG.log(System.Logger.Level.WARNING, "best-effort action failed: " + what, failure);
        }
    }

    /** An action that may throw, allowing checked exceptions in best-effort cleanup. */
    @FunctionalInterface
    public interface ThrowingAction<E extends Exception> {
        void run() throws E;
    }
}
