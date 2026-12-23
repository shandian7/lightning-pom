package com.lightningpom.pipeline.core.pipeline;

import java.util.Map;

/** Read-only names visible while compiling one condition. */
public record PipelineExpressionScope(
        Map<String, PipelineExpressionType> parameters,
        Map<String, Stage> stages,
        boolean matrixContext,
        boolean repeatContext) {

    public PipelineExpressionScope {
        parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
        stages = stages == null ? Map.of() : Map.copyOf(stages);
    }

    public record Stage(
            PipelineExpressionType status,
            PipelineExpressionType attempt,
            Map<String, PipelineExpressionType> outputs) {

        public Stage {
            status = status == null ? PipelineExpressionType.STRING : status;
            attempt = attempt == null ? PipelineExpressionType.NUMBER : attempt;
            outputs = outputs == null ? Map.of() : Map.copyOf(outputs);
        }

        public static Stage of(Map<String, PipelineExpressionType> outputs) {
            return new Stage(PipelineExpressionType.STRING, PipelineExpressionType.NUMBER, outputs);
        }
    }
}
