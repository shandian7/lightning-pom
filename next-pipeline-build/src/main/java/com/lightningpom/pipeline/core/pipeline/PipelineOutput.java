package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineParameter;
import java.util.Map;

/** One typed output published by a successful v2 stage. */
public record PipelineOutput(
        String name,
        PipelineParameter.Type type,
        String from,
        boolean secret,
        String description,
        Map<String, Object> schema,
        PipelineMatrix.Collect collect) {

    public PipelineOutput {
        type = type == null ? PipelineParameter.Type.STRING : type;
        description = description == null ? "" : description;
        schema = PipelineValues.immutableMap(schema);
        collect = collect == null ? PipelineMatrix.Collect.LIST : collect;
        secret = type == PipelineParameter.Type.SECRET;
    }

    public PipelineExpressionType expressionType() {
        return switch (type) {
            case STRING -> PipelineExpressionType.STRING;
            case NUMBER -> PipelineExpressionType.NUMBER;
            case BOOLEAN -> PipelineExpressionType.BOOLEAN;
            case JSON -> PipelineExpressionType.JSON;
            case SECRET -> PipelineExpressionType.SECRET;
        };
    }
}
