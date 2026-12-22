package com.lightningpom.pipeline.core.pipeline;

/** The concurrency key, priority and current state of one queue item. */
public record QueuePriority(String concurrencyKey, int priority, PipelineQueueItem.State state) {}
