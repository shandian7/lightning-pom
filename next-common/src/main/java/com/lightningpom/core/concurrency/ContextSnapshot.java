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
package com.lightningpom.core.concurrency;

import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionContext.Context;
import java.util.Map;
import java.util.Objects;
import org.slf4j.MDC;

/**
 * A submission-time snapshot of everything a background thread needs to act as the submitter: the permission
 * state and the request MDC.
 *
 * <p>{@link BoundedContextExecutor} is this component plus a concurrency bound and a witnessed ending. Owners
 * that throttle and end their pool themselves - a scheduler that skips a round when its claim budget is spent,
 * for instance - only need the context half, so they wrap their task directly:
 * {@code worker.execute(ContextSnapshot.capture().wrap(task))}. The snapshot is taken on the submitting thread
 * and restored on the worker, and the worker's MDC is cleared afterwards so a reused carrier never carries one
 * task's map into the next.
 */
public record ContextSnapshot(Context context, Map<String, String> mdc) {

    /**
     * Reads the submitting thread's context. Call this before handing work over; once the worker starts the
     * thread-local state is gone.
     */
    public static ContextSnapshot capture() {
        // The whole context travels - state included. Keeping only the snapshot would turn a named legacy
        // permit into an empty granted-nothing binding on the worker.
        return new ContextSnapshot(PermissionContext.currentContext(), MDC.getCopyOfContextMap());
    }

    /** Runs {@code job} on the worker with this snapshot, then clears the worker's MDC. */
    public Runnable wrap(Runnable job) {
        Objects.requireNonNull(job);
        return PermissionContext.capture(context, () -> {
            if (mdc != null) {
                MDC.setContextMap(mdc);
            }
            try {
                job.run();
            } finally {
                MDC.clear();
            }
        });
    }
}
