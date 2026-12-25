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
package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.asset.core.script.ScriptCommand;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptRunStatus;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.identity.client.AssetClient;
import com.lightningpom.identity.client.CommandRunView;
import com.lightningpom.identity.client.CreatedTrigger;
import com.lightningpom.identity.client.RevokedTrigger;
import com.lightningpom.identity.client.ScriptRecord;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The asset-owned script library, stated in memory for identity's script-route slice.
 *
 * <p>After the split the script routes live in identity while the rows and dispatch live in asset-operations.
 * This fixture stands in for that peer with the owning service's own ARGV encoding so the HTTP contract of the
 * routes can be checked without booting a second process; the byte-exact cross-service chain is a cluster IT.
 */
final class RecordingAssetClient implements AssetClient {

    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([^{}]+)}");

    private final ScriptApiTest.RecordingGateway gateway;
    private final Map<UUID, ScriptRecord> scripts = new ConcurrentHashMap<>();
    private final Map<UUID, ScriptRun> runs = new ConcurrentHashMap<>();
    private final Map<UUID, CommandRunView> views = new ConcurrentHashMap<>();

    RecordingAssetClient(ScriptApiTest.RecordingGateway gateway) {
        this.gateway = gateway;
    }

    void reset() {
        scripts.clear();
        runs.clear();
        views.clear();
    }

    @Override
    public ScriptRecord createScript(
            Principal caller,
            String name,
            String description,
            String body,
            ScriptKind kind,
            String defaultArgs,
            Instant now) {
        ScriptCommand.validate(kind, body);
        UUID id = UUID.randomUUID();
        ScriptRecord record = new ScriptRecord(
                id, caller.tenant(), name, description, body, defaultArgs, now, caller.id(), now, caller.id(), kind);
        scripts.put(id, record);
        return record;
    }

    @Override
    public UUID startScript(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.DISPATCH_COMMAND, caller.tenant());
        ScriptRecord script = require(scriptId);
        List<String> argv = script.kind() == ScriptKind.ARGV
                ? ScriptCommand.decode(script.body())
                : List.of("sh", "-c", script.body());
        List<String> expanded = new ArrayList<>(argv.size());
        for (String argument : argv) {
            Matcher matcher = VARIABLE.matcher(argument);
            StringBuilder out = new StringBuilder();
            while (matcher.find()) {
                String name = matcher.group(1);
                String value = variables == null ? null : variables.get(name);
                if (value == null) {
                    throw new IllegalArgumentException("script variable ${" + name + "} has no value");
                }
                matcher.appendReplacement(out, Matcher.quoteReplacement(value));
            }
            matcher.appendTail(out);
            expanded.add(out.toString());
        }
        UUID runId = UUID.randomUUID();
        String commandId = "c-" + runId;
        CommandResult result = gateway.dispatch(
                new com.lightningpom.core.agent.AgentRecord(
                        agentId, caller.tenant(), "fixture", "00fixturekey", "1.0.0", now, now, null),
                new com.lightningpom.protocol.CommandExecutionSpec(
                        commandId,
                        expanded,
                        null,
                        null,
                        timeoutMillis == null ? 30_000 : timeoutMillis,
                        Map.of(),
                        List.of(),
                        null));
        ScriptRunStatus status = result.timedOut()
                ? ScriptRunStatus.TIMED_OUT
                : result.exitCode() == null ? ScriptRunStatus.ABORTED : ScriptRunStatus.COMPLETED;
        runs.put(
                runId,
                new ScriptRun(
                        runId,
                        caller.tenant(),
                        scriptId,
                        agentId,
                        commandId,
                        caller.id(),
                        now,
                        result.exitCode(),
                        status));
        String wireStatus =
                status == ScriptRunStatus.COMPLETED ? (result.exitCode() == 0 ? "SUCCEEDED" : "FAILED") : status.name();
        long stamp = now.toEpochMilli();
        views.put(
                runId,
                new CommandRunView(
                        runId.toString(),
                        agentId.value().toString(),
                        commandId,
                        scriptId.toString(),
                        wireStatus,
                        status == ScriptRunStatus.TIMED_OUT ? "timed out" : null,
                        result.exitCode(),
                        result.stdoutSha256().toHex(),
                        result.stdoutBytes(),
                        result.stderrSha256().toHex(),
                        result.stderrBytes(),
                        result.truncated(),
                        result.outputIncomplete(),
                        false,
                        null,
                        null,
                        null,
                        List.of(),
                        null,
                        result.refusalCode(),
                        result.refusalField(),
                        stamp,
                        stamp,
                        stamp,
                        List.of()));
        return runId;
    }

    @Override
    public CommandRunView viewScriptRun(Principal caller, UUID scriptId, UUID runId, long after, int limit) {
        require(scriptId);
        CommandRunView view = views.get(runId);
        if (view == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no run " + runId);
        }
        return view;
    }

    @Override
    public PageResult<ScriptRun> pageScriptRuns(Principal caller, UUID scriptId, PageRequest request) {
        require(scriptId);
        List<ScriptRun> all = runs.values().stream()
                .filter(run -> run.scriptId().equals(scriptId))
                .sorted(Comparator.comparing(ScriptRun::startedAt).reversed())
                .toList();
        int from = Math.min((request.current() - 1) * request.size(), all.size());
        int to = Math.min(from + request.size(), all.size());
        return PageResult.of(all.subList(from, to), all.size(), request);
    }

    private ScriptRecord require(UUID scriptId) {
        ScriptRecord script = scripts.get(scriptId);
        if (script == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no script " + scriptId);
        }
        return script;
    }

    @Override
    public PageResult<ScriptRecord> pageScripts(Principal caller, String query, PageRequest request) {
        throw new UnsupportedOperationException("not exercised by this slice");
    }

    @Override
    public ScriptRecord findScript(Principal caller, UUID id) {
        throw new UnsupportedOperationException("not exercised by this slice");
    }

    @Override
    public ScriptRecord updateScript(
            Principal caller,
            UUID id,
            String name,
            String description,
            String body,
            ScriptKind kind,
            String defaultArgs,
            Instant expectedUpdatedAt,
            Instant now) {
        throw new UnsupportedOperationException("not exercised by this slice");
    }

    @Override
    public boolean deleteScript(Principal caller, UUID id, Instant now) {
        throw new UnsupportedOperationException("not exercised by this slice");
    }

    @Override
    public CreatedTrigger createScriptTrigger(
            Principal caller,
            UUID scriptId,
            String name,
            AgentId agentId,
            Map<String, String> variables,
            Integer minIntervalSeconds,
            Instant expiresAt,
            Instant now) {
        throw new UnsupportedOperationException("not exercised by this slice");
    }

    @Override
    public PageResult<ScriptTrigger> pageScriptTriggers(Principal caller, UUID scriptId, PageRequest request) {
        throw new UnsupportedOperationException("not exercised by this slice");
    }

    @Override
    public RevokedTrigger revokeScriptTrigger(Principal caller, UUID scriptId, UUID triggerId, Instant now) {
        throw new UnsupportedOperationException("not exercised by this slice");
    }

    @Override
    public DockerRegistry createDockerRegistry(
            Principal caller, TenantId tenant, String host, String username, String secret, Instant now) {
        throw new UnsupportedOperationException("not exercised by this slice");
    }

    @Override
    public PageResult<DockerRegistry> pageDockerRegistries(Principal caller, PageRequest request) {
        throw new UnsupportedOperationException("not exercised by this slice");
    }

    @Override
    public void deleteDockerRegistry(Principal caller, UUID id, Instant now) {
        throw new UnsupportedOperationException("not exercised by this slice");
    }
}
