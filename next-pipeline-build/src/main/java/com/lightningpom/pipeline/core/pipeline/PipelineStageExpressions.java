package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineParameter;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Builds expression scopes from the graph and compiles stage conditions with feature gating. */
final class PipelineStageExpressions {

    private final PipelineFeatures features;

    PipelineStageExpressions(PipelineFeatures features) {
        this.features = features;
    }

    PipelineExpressionType compile(
            String expression,
            Map<String, PipelineDraft.Stage> byKey,
            Set<String> allowedStages,
            Map<String, PipelineExpressionType> parameterTypes,
            boolean matrixContext,
            boolean repeatContext) {
        if (!features.conditions()) {
            throw new PipelineDagDisabledException("pipeline conditions are disabled");
        }
        return PipelineExpressionCompiler.compile(
                        expression, scope(byKey, allowedStages, parameterTypes, matrixContext, repeatContext))
                .type();
    }

    PipelineExpressionScope scope(
            Map<String, PipelineDraft.Stage> byKey,
            Set<String> allowedStages,
            Map<String, PipelineExpressionType> parameterTypes,
            boolean matrixContext,
            boolean repeatContext) {
        return new PipelineExpressionScope(
                parameterTypes, expressionStages(byKey, allowedStages), matrixContext, repeatContext);
    }

    private static Map<String, PipelineExpressionScope.Stage> expressionStages(
            Map<String, PipelineDraft.Stage> byKey, Set<String> allowedStages) {
        Map<String, PipelineExpressionScope.Stage> stages = new HashMap<>();
        for (String key : allowedStages) {
            Map<String, PipelineExpressionType> outputs = new HashMap<>();
            for (PipelineOutput output : byKey.get(key).orchestration().outputs()) {
                outputs.put(output.name(), expressionType(output.type()));
            }
            stages.put(key, PipelineExpressionScope.Stage.of(outputs));
        }
        return stages;
    }

    private static PipelineExpressionType expressionType(PipelineParameter.Type type) {
        return switch (type) {
            case STRING -> PipelineExpressionType.STRING;
            case NUMBER -> PipelineExpressionType.NUMBER;
            case BOOLEAN -> PipelineExpressionType.BOOLEAN;
            case JSON -> PipelineExpressionType.JSON;
            case SECRET -> PipelineExpressionType.SECRET;
        };
    }

    static void requireBoolean(String expression, PipelineExpressionType type) {
        if (type != PipelineExpressionType.BOOLEAN && type != PipelineExpressionType.ANY) {
            throw new PipelineConditionInvalidException("condition must evaluate to boolean: " + expression);
        }
    }
}
