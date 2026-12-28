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

/** Definition-level admission policy for v2 runs. */
public record PipelineConcurrency(
        String key, int maxActiveRuns, Integer maxActiveStages, OnLimit onLimit, int queueTtlSeconds, int priority) {

    public enum OnLimit {
        QUEUE,
        SKIP,
        FAIL
    }

    public PipelineConcurrency {
        maxActiveRuns = maxActiveRuns <= 0 ? 1 : maxActiveRuns;
        onLimit = onLimit == null ? OnLimit.QUEUE : onLimit;
        queueTtlSeconds = queueTtlSeconds <= 0 ? 3600 : queueTtlSeconds;
        priority = priority < 0 || priority > 9 ? 5 : priority;
    }

    public PipelineConcurrency withStageLimit(int defaultLimit) {
        return new PipelineConcurrency(
                key,
                maxActiveRuns,
                maxActiveStages == null ? Integer.valueOf(defaultLimit) : maxActiveStages,
                onLimit,
                queueTtlSeconds,
                priority);
    }
}
