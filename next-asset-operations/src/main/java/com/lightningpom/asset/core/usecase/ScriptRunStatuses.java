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

import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.script.ScriptRunStatus;
import com.lightningpom.protocol.CommandResult;

/**
 * The outcome mappings shared by the synchronous and asynchronous halves of {@link RunScriptUseCase}.
 *
 * <p>A null exit code means the process did not exit; whether that was a stop or a deadline is the timeout
 * flag's call, not a second guess.
 */
final class ScriptRunStatuses {

    private ScriptRunStatuses() {}

    static CommandRunStatus runStatus(CommandResult result) {
        if (result.timedOut()) {
            return CommandRunStatus.TIMED_OUT;
        }
        if (result.exitCode() == null) {
            return CommandRunStatus.ABORTED;
        }
        return result.exitCode() == 0 ? CommandRunStatus.SUCCEEDED : CommandRunStatus.FAILED;
    }

    static String failureOf(CommandResult result) {
        if (result.timedOut() || result.exitCode() == null || result.exitCode() == 0) {
            return null;
        }
        return CommandRun.EXIT_CODE;
    }

    static ScriptRunStatus statusOf(CommandResult result) {
        if (result.timedOut()) {
            return ScriptRunStatus.TIMED_OUT;
        }
        if (result.exitCode() == null) {
            return ScriptRunStatus.ABORTED;
        }
        return result.exitCode() == 0 ? ScriptRunStatus.COMPLETED : ScriptRunStatus.FAILED;
    }
}
