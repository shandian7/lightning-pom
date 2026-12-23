package com.lightningpom.observability.core.observation;

/**
 * The metrics a 5-minute rollup stores one row per bucket for (M13a).
 *
 * <p>The names are the wire-facing words, not column names: the rollup table's CHECK and this enum move
 * together, and the history read route will translate CPU/LOAD/MEMORY/DISK into the console's labels.
 */
public enum AgentMetricKind {
    CPU,
    LOAD1,
    LOAD5,
    LOAD15,
    MEMORY,
    DISK,
    PROCESS_COUNT
}
