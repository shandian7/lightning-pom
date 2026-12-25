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
package com.lightningpom.asset.internal;

import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.script.Script;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.protocol.OpaqueBytes;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * The bodies the internal routes read and answer.
 *
 * <p>The field names are the ones the calling service's own records carry, so the answer is the row the
 * caller asked for rather than a translation of it. Times travel as epoch milliseconds for the same reason
 * the rest of the platform's request bodies do: a timestamp is a number here, not a string to be parsed.
 */
final class InternalApi {

    private InternalApi() {}

    /** One script of the caller's tenant. */
    record FindScriptRequest(String tenantId, String id) {}

    /** One command run of the caller's tenant. */
    record FindCommandRunRequest(String tenantId, String id) {}

    /** One spool slot, named by the transfer that will use it. */
    record TransferRequest(String transferId) {}

    /** One file off one machine. */
    record PullFileRequest(
            String tenantId,
            String agentId,
            String transferId,
            String rootId,
            String relativePath,
            long nowEpochMillis) {}

    /** One script run. */
    record RunScriptRequest(
            String scriptId,
            String agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            long nowEpochMillis) {}

    /** One script run whose caller wants both of its identities. */
    record StartTrackedScriptRequest(
            String scriptId,
            String agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Map<String, String> environment,
            long nowEpochMillis) {}

    /** One script, as the reading service needs it. */
    record ScriptSummary(UUID id, ScriptKind kind) {}

    /** One command run, as the reading service needs it. */
    record CommandRunSummary(
            UUID id,
            String commandId,
            CommandRunStatus status,
            String failureReason,
            Integer exitCode,
            int stdoutBytes,
            int stderrBytes) {

        static CommandRunSummary of(CommandRun run) {
            return new CommandRunSummary(
                    run.id(),
                    run.commandId(),
                    run.status(),
                    run.failureReason(),
                    run.exitCode(),
                    run.stdoutBytes(),
                    run.stderrBytes());
        }
    }

    /** One published file: where it landed, how big it is and what it hashes to. */
    record PulledSummary(Path destination, long sizeBytes, OpaqueBytes sha256) {}

    /** One spool slot, named by the path this service published it under. */
    record SpoolSlot(String path) {}

    /** One tracked run: the script run's id and the command run it belongs to. */
    record TrackedScriptRun(UUID scriptRunId, CommandRunSummary commandRun) {}

    /** One stored script, with the fields the reading service keeps. */
    record ScriptRecord(
            UUID id,
            TenantId tenant,
            String name,
            String description,
            String body,
            String defaultArgs,
            Instant createdAt,
            String createdBy,
            Instant updatedAt,
            String updatedBy,
            ScriptKind kind) {

        static ScriptRecord of(Script script) {
            return new ScriptRecord(
                    script.id(),
                    script.tenant(),
                    script.name(),
                    script.description(),
                    script.body(),
                    script.defaultArgs(),
                    script.createdAt(),
                    script.createdBy(),
                    script.updatedAt(),
                    script.updatedBy(),
                    script.kind());
        }
    }

    /** The content of a script, as a write carries it. */
    record ScriptContent(
            String name,
            String description,
            String body,
            ScriptKind kind,
            String defaultArgs,
            Long expectedUpdatedAtEpochMillis,
            long nowEpochMillis) {}

    /** The content of a script, as a replacement write carries it. */
    record UpdateScriptRequest(
            String id,
            String name,
            String description,
            String body,
            ScriptKind kind,
            String defaultArgs,
            long expectedUpdatedAtEpochMillis,
            long nowEpochMillis) {}

    /** The removal of one script. */
    record DeleteScriptRequest(String id, long nowEpochMillis) {}

    /** One page of the script library. */
    record PageScriptsRequest(String query, Integer current, Integer size) {}

    /** One page of one script's history. */
    record PageScriptRunsRequest(String scriptId, Integer current, Integer size) {}

    /** One page of one script's public doors. */
    record PageScriptTriggersRequest(String scriptId, Integer current, Integer size) {}

    /** One poll of one script run. */
    record ViewScriptRunRequest(String scriptId, String runId, long after, int limit) {}

    /** One script run to start. */
    record StartScriptRequest(
            String scriptId,
            String agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            long nowEpochMillis) {}

    /** One public door to mint. */
    record CreateTriggerRequest(
            String scriptId,
            String name,
            String agentId,
            Map<String, String> variables,
            Integer minIntervalSeconds,
            Long expiresAtEpochMillis,
            long nowEpochMillis) {}

    /** One public door to close. */
    record RevokeTriggerRequest(String scriptId, String triggerId, long nowEpochMillis) {}

    /** One private registry to record. */
    record CreateDockerRegistryRequest(String host, String username, String secret, long nowEpochMillis) {}

    /** The answer to a deletion: whether there was a row to remove. */
    record DeletedScript(boolean deleted) {}

    /** The answer to a start: the id every later poll is addressed by. */
    record StartedScript(UUID runId) {}

    /** A freshly minted public door: the row, and the plaintext token. */
    record CreatedTrigger(ScriptTrigger trigger, String token) {}

    /** The answer to closing one public door. */
    record RevokedTrigger(UUID id, boolean revoked) {}

    /** One asset, as the reader asked for it. */
    record McpAssetRequest(String assetId) {}

    /** One page of the script library, as the reader asked for it. */
    record McpScriptsRequest(String query, Integer current, Integer size) {}

    /** One script, as the reader asked for it. */
    record McpScriptRequest(String scriptId) {}

    /** One page of the service definitions, as the reader asked for it. */
    record McpServicesRequest(Integer current, Integer size) {}

    /** The tail of one service's log. */
    record McpServiceLogsRequest(String serviceId, Integer tailLines) {}

    /** One service to act on. */
    record McpServiceActionRequest(String serviceId, String confirmName) {}

    /** One page of private registries. */
    record PageDockerRegistriesRequest(Integer current, Integer size) {}

    /** One registry to remove, named by id, and the request's instant. */
    record DeleteRegistryRequest(String id, long nowEpochMillis) {}
}
