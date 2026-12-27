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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptRun;
import java.util.Map;

/**
 * The audit detail of one script run: ids, kind, outcome and counts, never the rendered body or a variable value.
 *
 * <p>Extracted from {@link RunScriptUseCase}; the append itself stays there.
 */
final class ScriptRunDescription {

    private ScriptRunDescription() {}

    static String describe(
            ScriptRun run,
            ScriptKind kind,
            boolean outputIncomplete,
            Map<String, String> variables,
            Map<String, String> secretRefs) {
        int variableCount = variables == null ? 0 : variables.size();
        int secretCount = secretRefs == null ? 0 : secretRefs.size();
        return AuditDetails.of(
                "runId",
                run.id(),
                "agentId",
                run.agentId(),
                "commandId",
                run.commandId(),
                "kind",
                kind,
                "status",
                run.status(),
                "exit",
                run.exitCode(),
                "outputIncomplete",
                outputIncomplete,
                "variables",
                variableCount,
                "secrets",
                secretCount);
    }
}
