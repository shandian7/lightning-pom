package com.lightningpom.observability.core.alert;

/**
 * The predicates the engine evaluates. All of them are thresholds: the failure-shaped ones use a window of N=1,
 * so one state machine covers every rule; the resource one compares the latest agent sample.
 */
public enum AlertRuleType {
    AGENT_STALE,
    TRANSFER_STALLED,
    TRANSFER_FAILED,
    BUILD_FAILED,
    RELEASE_FAILED_OR_PARTIAL,
    AGENT_RESOURCE,
    SERVICE_FAILED,
    SERVICE_UNHEALTHY
}
