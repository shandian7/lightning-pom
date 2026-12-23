package com.lightningpom.pipeline.core.pipeline;

/**
 * How a persisted stage log chunk is stored.
 *
 * <p>The platform writes the identity encoding today; gzip is declared because the column and its CHECK
 * are the vocabulary, and a second encoding has to be a name both dialects agree on rather than a
 * literal that only one side writes.
 */
public enum PipelineLogEncoding {
    IDENTITY,
    GZIP
}
