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
package com.lightningpom.core.pipeline;

import java.util.List;

/** Bounded automatic retry policy for one v2 stage instance. */
public record PipelineRetry(
        int maxAttempts,
        Backoff backoff,
        int initialDelaySeconds,
        int maxDelaySeconds,
        List<On> retryOn,
        String retryIf) {

    public enum Backoff {
        FIXED,
        EXPONENTIAL
    }

    public enum On {
        FAILED,
        TIMEOUT,
        ABNORMAL
    }

    public PipelineRetry {
        maxAttempts = maxAttempts <= 0 ? 1 : maxAttempts;
        backoff = backoff == null ? Backoff.EXPONENTIAL : backoff;
        initialDelaySeconds = initialDelaySeconds < 0 ? 0 : initialDelaySeconds;
        maxDelaySeconds = maxDelaySeconds <= 0 ? 300 : maxDelaySeconds;
        retryOn = retryOn == null ? List.of(On.FAILED, On.TIMEOUT) : List.copyOf(retryOn);
    }
}
