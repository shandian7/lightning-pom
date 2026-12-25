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
package com.lightningpom.core.script;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One execution of one stored script on one machine: who asked, when, which command it became, and how it
 * ended.
 *
 * <p>The row deliberately carries no body and no output. The command channel reports digests and byte
 * counts rather than the bytes themselves (the design's output boundary), and the body is the script's own
 * column - a copy here would be a second version of it that could disagree with the library.
 *
 * <p>{@code commandId} is the handle the existing command routes already understand: an operator reading
 * this history can abort the run, or ask what became of a filed abort, with the same id the machine saw.
 *
 * <p>{@code exitCode} is null for {@link ScriptRunStatus#ABORTED} and {@link ScriptRunStatus#TIMED_OUT},
 * because the process did not exit; the status says which of the two happened.
 */
public record ScriptRun(
        UUID id,
        TenantId tenant,
        UUID scriptId,
        AgentId agentId,
        String commandId,
        String actor,
        Instant startedAt,
        Integer exitCode,
        ScriptRunStatus status) {

    public static final int MAX_COMMAND_ID_CHARS = 64;
    public static final int MAX_ACTOR_CHARS = 64;

    public ScriptRun {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(scriptId, "scriptId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(startedAt, "startedAt");
        Objects.requireNonNull(status, "status");
        commandId = requireText(commandId, "commandId", MAX_COMMAND_ID_CHARS);
        actor = requireText(actor, "actor", MAX_ACTOR_CHARS);
        if (status == ScriptRunStatus.ABORTED || status == ScriptRunStatus.TIMED_OUT) {
            if (exitCode != null) {
                throw new IllegalArgumentException(
                        status + " means the process did not exit, so exitCode" + " must be null, not " + exitCode);
            }
        } else if (exitCode == null) {
            throw new IllegalArgumentException(status + " needs the process's exit code");
        }
    }

    private static String requireText(String value, String what, int max) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(what + " is required");
        }
        if (value.length() > max) {
            throw new IllegalArgumentException(what + " is longer than " + max + " characters");
        }
        return value;
    }
}
