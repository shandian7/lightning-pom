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
                maxActiveStages == null ? defaultLimit : maxActiveStages,
                onLimit,
                queueTtlSeconds,
                priority);
    }
}
