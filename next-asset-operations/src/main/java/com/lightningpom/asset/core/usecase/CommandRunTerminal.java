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

import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The one way a command run row is closed: a null result means the transport answered without a command result,
 * so no digest and no byte count is written, and a real result contributes its digests, counts and two flags.
 *
 * <p>The script runner and the command run share this shape because they share the row: two copies would let a
 * column drift apart from the store's UPDATE and turn one of the two paths into a writer of half a row.
 */
final class CommandRunTerminal {

    private CommandRunTerminal() {}

    static void finish(
            CommandRunStore runs,
            TenantId tenant,
            UUID runId,
            CommandRunStatus status,
            String failureReason,
            CommandResult result,
            Instant at) {
        String stdout = result == null ? null : result.stdoutSha256().hex();
        String stderr = result == null ? null : result.stderrSha256().hex();
        int stdoutBytes = result == null ? 0 : result.stdoutBytes();
        int stderrBytes = result == null ? 0 : result.stderrBytes();
        boolean truncated = result != null && result.truncated();
        boolean incomplete = result != null && result.outputIncomplete();
        runs.finish(
                tenant,
                runId,
                status,
                failureReason,
                result == null ? null : result.exitCode(),
                stdout,
                stdoutBytes,
                stderr,
                stderrBytes,
                truncated,
                incomplete,
                // The proof travels with the terminal write so a reader of the row sees what decided, not
                // only what happened. A result that never arrived leaves all seven null.
                result == null ? null : result.policyId(),
                result == null ? null : result.cwdRootId(),
                result == null ? null : result.cwdRelative(),
                result == null ? List.of() : result.envNames(),
                result == null ? null : result.envSha256(),
                result == null ? null : result.refusalCode(),
                result == null ? null : result.refusalField(),
                at);
    }
}
