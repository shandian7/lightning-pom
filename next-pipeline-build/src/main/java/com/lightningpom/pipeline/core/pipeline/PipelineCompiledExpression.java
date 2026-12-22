package com.lightningpom.pipeline.core.pipeline;

import java.util.List;
import java.util.Set;

/** A validated expression tree retained for the v2 executor's bounded evaluator. */
public final class PipelineCompiledExpression {

    private final String source;
    private final PipelineExpressionType type;
    private final Set<String> references;
    private final Node root;

    PipelineCompiledExpression(String source, PipelineExpressionType type, Set<String> references, Node root) {
        this.source = source;
        this.type = type;
        this.references = Set.copyOf(references);
        this.root = root;
    }

    public String source() {
        return source;
    }

    public PipelineExpressionType type() {
        return type;
    }

    public Set<String> references() {
        return references;
    }

    Node root() {
        return root;
    }

    interface Node {}

    record Literal(Object value, PipelineExpressionType type) implements Node {}

    record Variable(List<String> path) implements Node {}

    record Function(String name, List<Node> arguments) implements Node {}

    record Unary(String operator, Node argument) implements Node {}

    record Binary(String operator, Node left, Node right) implements Node {}

    record ListValue(List<Node> items) implements Node {}
}
