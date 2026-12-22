package com.lightningpom.pipeline.core.pipeline;

/** Static types understood by the declarative condition compiler. */
public enum PipelineExpressionType {
    STRING,
    NUMBER,
    BOOLEAN,
    JSON,
    LIST,
    NULL,
    SECRET,
    ANY
}
