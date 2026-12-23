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
