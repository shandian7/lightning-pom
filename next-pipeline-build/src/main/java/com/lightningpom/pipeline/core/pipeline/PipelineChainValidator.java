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

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineParameter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Save-time validation for same-tenant chain edges and their bounded expressions. */
public final class PipelineChainValidator {

    public static final int MAX_OUT_EDGES = 8;
    public static final int MAX_IN_EDGES = 32;
    public static final int MAX_CHAIN_DEPTH = 16;
    private static final Set<String> READ_ONLY_ROOTS = Set.of("params", "outputs", "run", "system");
    private static final Duration EXPRESSION_TIMEOUT = Duration.ofMillis(50);

    private PipelineChainValidator() {}

    public static void validate(
            PipelineDefinition upstream, PipelineDefinition downstream, PipelineChainTrigger chain) {
        validate(upstream, downstream, downstream.options(), chain);
    }

    public static void validate(
            PipelineDefinition upstream,
            PipelineDefinition downstream,
            PipelineDefinitionOptions downstreamOptions,
            PipelineChainTrigger chain) {
        requireTenantEdge(upstream, downstream, chain);
        requireDefinitions(upstream, downstream, chain);
        Map<String, PipelineExpressionType> parameters =
                parameterTypes(upstream.options().parameters());
        PipelineExpressionScope scope = new PipelineExpressionScope(parameters, Map.of(), false, false);
        Set<String> secretOutputs = secretOutputs(upstream);
        validateWhen(chain, scope, secretOutputs);
        validateMapping(chain, downstreamOptions, scope, secretOutputs);
    }

    private static void requireTenantEdge(
            PipelineDefinition upstream, PipelineDefinition downstream, PipelineChainTrigger chain) {
        if (chain.grantId() == null
                && (!upstream.tenantId().equals(chain.tenantId())
                        || !downstream.tenantId().equals(chain.tenantId()))) {
            throw new PipelineChainInvalidException("pipeline chains must stay within one tenant");
        }
        // A grant-backed edge crosses tenants by design; the grant itself is validated by the use case
        // and re-validated at dispatch, so only the shape checks below apply here.
    }

    private static void requireDefinitions(
            PipelineDefinition upstream, PipelineDefinition downstream, PipelineChainTrigger chain) {
        if (!upstream.id().equals(chain.upstreamDefinitionId())
                || !downstream.id().equals(chain.downstreamDefinitionId())) {
            throw new PipelineChainInvalidException("pipeline chain definitions do not match");
        }
        if (chain.downstreamDefinitionVersion() != null
                && chain.downstreamDefinitionVersion() > downstream.definitionVersion()) {
            throw new PipelineChainInvalidException("downstream definition revision does not exist");
        }
    }

    private static void validateWhen(
            PipelineChainTrigger chain, PipelineExpressionScope scope, Set<String> secretOutputs) {
        if (chain.whenExpression() != null && !chain.whenExpression().isBlank()) {
            PipelineCompiledExpression when = PipelineExpressionCompiler.compile(chain.whenExpression(), scope);
            if (when.type() != PipelineExpressionType.BOOLEAN) {
                throw new PipelineChainInvalidException("pipeline chain when expression must return a boolean");
            }
            validateReferences(when, secretOutputs);
        }
    }

    private static void validateMapping(
            PipelineChainTrigger chain,
            PipelineDefinitionOptions downstreamOptions,
            PipelineExpressionScope scope,
            Set<String> secretOutputs) {
        Map<String, PipelineParameter> downstreamParameters = new HashMap<>();
        for (PipelineParameter parameter : downstreamOptions.parameters()) {
            downstreamParameters.put(parameter.name(), parameter);
        }
        for (Map.Entry<String, String> mapping : chain.parameterMapping().entrySet()) {
            validateMapping(mapping, downstreamParameters, scope, secretOutputs);
        }
    }

    private static void validateMapping(
            Map.Entry<String, String> mapping,
            Map<String, PipelineParameter> downstreamParameters,
            PipelineExpressionScope scope,
            Set<String> secretOutputs) {
        PipelineParameter target = downstreamParameters.get(mapping.getKey());
        if (target == null) {
            throw new PipelineChainInvalidException("unknown downstream chain parameter " + mapping.getKey());
        }
        if (target.secret()) {
            throw new PipelineChainInvalidException("secret parameters cannot be passed through a chain");
        }
        PipelineCompiledExpression expression = PipelineExpressionCompiler.compile(mapping.getValue(), scope);
        if (expression.type() == PipelineExpressionType.SECRET) {
            throw new PipelineChainInvalidException("secret values cannot be passed through a chain");
        }
        validateReferences(expression, secretOutputs);
    }

    public static void validateGraph(List<PipelineChainTrigger> chains) {
        Map<UUID, List<PipelineChainTrigger>> outgoing = new HashMap<>();
        Map<UUID, Integer> incoming = new HashMap<>();
        for (PipelineChainTrigger chain : chains) {
            outgoing.computeIfAbsent(chain.upstreamDefinitionId(), _ -> new ArrayList<>())
                    .add(chain);
            incoming.merge(chain.downstreamDefinitionId(), 1, Integer::sum);
        }
        for (List<PipelineChainTrigger> edges : outgoing.values()) {
            if (edges.size() > MAX_OUT_EDGES) {
                throw new PipelineChainLimitExceededException("pipeline chain fan-out exceeds 8 edges");
            }
        }
        for (Integer count : incoming.values()) {
            if (count > MAX_IN_EDGES) {
                throw new PipelineChainLimitExceededException("pipeline chain fan-in exceeds 32 edges");
            }
        }
        Map<UUID, Integer> state = new HashMap<>();
        for (UUID definition : outgoing.keySet()) {
            visit(definition, outgoing, state);
        }
    }

    public static boolean whenMatches(
            PipelineChainTrigger chain,
            List<PipelineParameter> parameters,
            List<PipelineOutput> outputs,
            Map<String, Object> context) {
        if (chain.whenExpression() == null || chain.whenExpression().isBlank()) {
            return true;
        }
        PipelineCompiledExpression expression = PipelineExpressionCompiler.compile(
                chain.whenExpression(),
                new PipelineExpressionScope(parameterTypes(parameters), Map.of(), false, false));
        Object value = evaluate(expression, context);
        return value instanceof Boolean matched && matched;
    }

    public static Map<String, Object> resolveMapping(
            PipelineChainTrigger chain,
            List<PipelineParameter> upstreamParameters,
            PipelineDefinitionOptions downstreamOptions,
            UUID downstreamId,
            Map<String, Object> context) {
        PipelineExpressionScope scope =
                new PipelineExpressionScope(parameterTypes(upstreamParameters), Map.of(), false, false);
        Map<String, Object> values = new LinkedHashMap<>();
        for (Map.Entry<String, String> mapping : chain.parameterMapping().entrySet()) {
            PipelineCompiledExpression expression = PipelineExpressionCompiler.compile(mapping.getValue(), scope);
            values.put(mapping.getKey(), evaluate(expression, context));
        }
        PipelineParameterResolver.Resolved resolved =
                PipelineParameterResolver.resolve(downstreamOptions, downstreamId, values);
        return resolved.values();
    }

    private static void visit(
            UUID definition, Map<UUID, List<PipelineChainTrigger>> outgoing, Map<UUID, Integer> state) {
        int current = state.getOrDefault(definition, 0);
        if (current == 2) {
            return;
        }
        if (current == 1) {
            throw new PipelineChainCycleException("pipeline chain graph contains a cycle");
        }
        state.put(definition, 1);
        for (PipelineChainTrigger edge : outgoing.getOrDefault(definition, List.of())) {
            visit(edge.downstreamDefinitionId(), outgoing, state);
        }
        state.put(definition, 2);
    }

    private static void validateReferences(PipelineCompiledExpression expression, Set<String> secretOutputs) {
        for (String reference : expression.references()) {
            String root = reference.substring(0, reference.indexOf('.'));
            if (!READ_ONLY_ROOTS.contains(root)) {
                throw new PipelineChainInvalidException("pipeline chain expression cannot read " + root);
            }
            if (reference.startsWith("outputs.")
                    && secretOutputs.stream()
                            .anyMatch(secret -> reference.equals("outputs." + secret)
                                    || reference.startsWith("outputs." + secret + "."))) {
                throw new PipelineChainInvalidException("secret outputs cannot be passed through a chain");
            }
        }
    }

    private static Object evaluate(PipelineCompiledExpression expression, Map<String, Object> context) {
        try {
            return PipelineExpressionEvaluator.evaluate(expression, context, EXPRESSION_TIMEOUT);
        } catch (PipelineConditionInvalidException invalid) {
            throw invalid;
        } catch (RuntimeException invalid) {
            throw new PipelineChainInvalidException("pipeline chain expression evaluation failed", invalid);
        }
    }

    private static Map<String, PipelineExpressionType> parameterTypes(List<PipelineParameter> parameters) {
        Map<String, PipelineExpressionType> types = new LinkedHashMap<>();
        for (PipelineParameter parameter : parameters) {
            types.put(
                    parameter.name(),
                    switch (parameter.type()) {
                        case STRING -> PipelineExpressionType.STRING;
                        case NUMBER -> PipelineExpressionType.NUMBER;
                        case BOOLEAN -> PipelineExpressionType.BOOLEAN;
                        case JSON -> PipelineExpressionType.JSON;
                        case SECRET -> PipelineExpressionType.SECRET;
                    });
        }
        return types;
    }

    private static Set<String> secretOutputs(PipelineDefinition definition) {
        Set<String> outputs = new HashSet<>();
        for (PipelineStageDefinition stage : definition.stages()) {
            for (PipelineOutput output : stage.orchestration().outputs()) {
                if (output.secret()) {
                    outputs.add(output.name());
                }
            }
        }
        return outputs;
    }
}
