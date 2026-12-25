/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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
