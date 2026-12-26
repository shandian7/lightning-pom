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

import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import java.util.List;

/** Deterministic writer for stage orchestration fragments: join, retry, matrix, repeat, sub-pipeline and outputs. */
final class PipelineOrchestrationJson {

    private PipelineOrchestrationJson() {}

    static String write(PipelineStageOrchestration orchestration) {
        return write(orchestration, null);
    }

    static String write(PipelineStageOrchestration orchestration, PipelineFailurePolicy failurePolicy) {
        StringBuilder out = new StringBuilder(256);
        out.append('{');
        PipelineJsonWriter.field(out, "when", orchestration.when());
        PipelineJoin join = orchestration.join();
        if (join != null && join.declared()) {
            StringBuilder value = new StringBuilder(96);
            value.append('{');
            PipelineJsonWriter.field(value, "mode", join.mode().name());
            PipelineJsonWriter.field(value, "quorum", join.quorum());
            PipelineJsonWriter.field(value, "cancelRemaining", join.cancelRemaining());
            PipelineJsonWriter.rawField(out, "join", value.append('}').toString());
        }
        if (orchestration.retry() != null) {
            PipelineRetry retry = orchestration.retry();
            StringBuilder value = new StringBuilder(160);
            value.append('{');
            PipelineJsonWriter.field(value, "maxAttempts", retry.maxAttempts());
            PipelineJsonWriter.field(value, "backoff", retry.backoff().name());
            PipelineJsonWriter.field(value, "initialDelaySeconds", retry.initialDelaySeconds());
            PipelineJsonWriter.field(value, "maxDelaySeconds", retry.maxDelaySeconds());
            PipelineJsonWriter.rawField(
                    value,
                    "retryOn",
                    PipelineDefinitionJson.writeValue(
                            retry.retryOn().stream().map(Enum::name).toList()));
            PipelineJsonWriter.field(value, "retryIf", retry.retryIf());
            PipelineJsonWriter.rawField(out, "retry", value.append('}').toString());
        }
        if (orchestration.matrix() != null) {
            PipelineJsonWriter.rawField(out, "matrix", writeMatrix(orchestration.matrix()));
        }
        if (orchestration.repeat() != null) {
            PipelineJsonWriter.rawField(out, "repeat", writeRepeat(orchestration.repeat()));
        }
        if (orchestration.pipeline() != null) {
            PipelineJsonWriter.rawField(out, "pipeline", writeSubPipeline(orchestration.pipeline()));
        }
        if (!orchestration.outputs().isEmpty()) {
            PipelineJsonWriter.rawField(out, "outputs", writeOutputs(orchestration.outputs()));
        }
        PipelineJsonWriter.field(out, "concurrencyKey", orchestration.concurrencyKey());
        if (orchestration.approval() != null) {
            PipelineApprovalPolicy approval = orchestration.approval();
            StringBuilder value = new StringBuilder(96);
            value.append('{');
            PipelineJsonWriter.field(value, "scope", approval.scope().name());
            PipelineJsonWriter.field(value, "quorum", approval.quorum());
            PipelineJsonWriter.field(value, "onReject", approval.onReject());
            PipelineJsonWriter.rawField(out, "approval", value.append('}').toString());
        }
        if (requiresFailurePolicyProjection(failurePolicy)) {
            PipelineJsonWriter.field(out, "failurePolicy", failurePolicy.name());
        }
        return out.append('}').toString();
    }

    private static String writeMatrix(PipelineMatrix matrix) {
        StringBuilder out = new StringBuilder(256);
        out.append('{');
        PipelineJsonWriter.rawField(out, "axes", PipelineDefinitionJson.writeValue(matrix.axes()));
        if (!matrix.include().isEmpty()) {
            PipelineJsonWriter.rawField(out, "include", PipelineDefinitionJson.writeValue(matrix.include()));
        }
        if (!matrix.exclude().isEmpty()) {
            PipelineJsonWriter.rawField(out, "exclude", PipelineDefinitionJson.writeValue(matrix.exclude()));
        }
        PipelineJsonWriter.field(out, "maxInstances", matrix.maxInstances());
        PipelineJsonWriter.field(out, "failureMode", matrix.failureMode().name());
        PipelineJsonWriter.field(out, "quorum", matrix.quorum());
        PipelineJsonWriter.field(out, "maxFailures", matrix.maxFailures());
        PipelineJsonWriter.field(out, "collect", matrix.collect().name());
        return out.append('}').toString();
    }

    private static String writeRepeat(PipelineRepeat repeat) {
        StringBuilder out = new StringBuilder(192);
        out.append('{');
        PipelineJsonWriter.field(out, "mode", repeat.mode().name());
        PipelineJsonWriter.field(out, "items", repeat.items());
        PipelineJsonWriter.field(out, "when", repeat.when());
        PipelineJsonWriter.field(out, "breakWhen", repeat.breakWhen());
        PipelineJsonWriter.field(out, "maxIterations", repeat.maxIterations());
        PipelineJsonWriter.field(out, "maxParallel", repeat.maxParallel());
        PipelineJsonWriter.field(out, "collect", repeat.collect());
        PipelineJsonWriter.field(out, "failureMode", repeat.failureMode().name());
        PipelineJsonWriter.field(out, "maxFailures", repeat.maxFailures());
        return out.append('}').toString();
    }

    private static String writeSubPipeline(PipelineSubPipeline pipeline) {
        StringBuilder out = new StringBuilder(192);
        out.append('{');
        PipelineJsonWriter.field(out, "definitionId", pipeline.definitionId());
        PipelineJsonWriter.field(out, "version", pipeline.version());
        PipelineJsonWriter.field(out, "mode", pipeline.mode().name());
        if (!pipeline.parameters().isEmpty()) {
            PipelineJsonWriter.rawField(out, "parameters", PipelineDefinitionJson.writeValue(pipeline.parameters()));
        }
        if (!pipeline.outputMapping().isEmpty()) {
            PipelineJsonWriter.rawField(
                    out, "outputMapping", PipelineDefinitionJson.writeValue(pipeline.outputMapping()));
        }
        if (!pipeline.artifactMapping().isEmpty()) {
            PipelineJsonWriter.rawField(
                    out, "artifactMapping", PipelineDefinitionJson.writeValue(pipeline.artifactMapping()));
        }
        PipelineJsonWriter.field(out, "cancelChildren", pipeline.cancelChildren());
        return out.append('}').toString();
    }

    private static String writeOutputs(List<PipelineOutput> outputs) {
        StringBuilder out = new StringBuilder(Math.max(2, outputs.size() * 128));
        out.append('[');
        for (int index = 0; index < outputs.size(); index++) {
            if (index > 0) {
                out.append(',');
            }
            PipelineOutput output = outputs.get(index);
            out.append('{');
            PipelineJsonWriter.field(out, "name", output.name());
            PipelineJsonWriter.field(out, "type", output.type().name());
            PipelineJsonWriter.field(out, "from", output.from());
            PipelineJsonWriter.field(out, "secret", output.secret());
            PipelineJsonWriter.field(out, "description", output.description());
            if (!output.schema().isEmpty()) {
                PipelineJsonWriter.rawField(out, "schema", PipelineDefinitionJson.writeValue(output.schema()));
            }
            PipelineJsonWriter.field(out, "collect", output.collect().name());
            out.append('}');
        }
        return out.append(']').toString();
    }

    static boolean requiresFailurePolicyProjection(PipelineFailurePolicy failurePolicy) {
        return failurePolicy == PipelineFailurePolicy.STOP_PIPELINE
                || failurePolicy == PipelineFailurePolicy.STOP_BRANCH;
    }

    static boolean hasOrchestration(PipelineStageOrchestration orchestration) {
        return orchestration != null
                && (orchestration.when() != null
                        || orchestration.join().declared()
                        || orchestration.retry() != null
                        || orchestration.matrix() != null
                        || orchestration.repeat() != null
                        || orchestration.pipeline() != null
                        || !orchestration.outputs().isEmpty()
                        || orchestration.concurrencyKey() != null
                        || orchestration.approval() != null);
    }
}
