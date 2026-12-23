package com.lightningpom.pipeline.core.pipeline;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Compiles the documented safe expression subset without code loading, I/O or reflection. Tokenizing, parsing,
 * regex safety and type checking live in their own package-private collaborators.
 */
public final class PipelineExpressionCompiler {

    public static final int MAX_EXPRESSION_BYTES = 4 * 1024;

    private PipelineExpressionCompiler() {}

    public static PipelineCompiledExpression compile(String source, PipelineExpressionScope scope) {
        return compile(source, scope, false);
    }

    public static PipelineCompiledExpression compileMapping(String source, PipelineExpressionScope scope) {
        return compile(source, scope, true);
    }

    private static PipelineCompiledExpression compile(
            String source, PipelineExpressionScope scope, boolean allowSecret) {
        if (source == null || source.isBlank()) {
            throw new PipelineConditionInvalidException("condition expression is required");
        }
        if (source.getBytes(StandardCharsets.UTF_8).length > MAX_EXPRESSION_BYTES) {
            throw new PipelineConditionInvalidException("condition expression exceeds 4 KiB");
        }
        List<PipelineExpressionTokenizer.Token> tokens = PipelineExpressionTokenizer.tokenize(source);
        PipelineCompiledExpression.Node root = PipelineExpressionParser.parse(tokens);
        PipelineExpressionScope effectiveScope =
                scope == null ? new PipelineExpressionScope(null, null, false, false) : scope;
        PipelineExpressionTypeChecker checker = new PipelineExpressionTypeChecker(effectiveScope);
        PipelineExpressionType type = checker.check(root);
        if (type == PipelineExpressionType.SECRET && !allowSecret) {
            throw new PipelineConditionInvalidException(
                    "secret values may only be checked for null or with isAvailable(...)");
        }
        return new PipelineCompiledExpression(source, type, checker.references(), root);
    }
}
