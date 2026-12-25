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

import com.lightningpom.asset.controlplane.controller.CommandRunView;
import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.usecase.CreateDockerRegistryUseCase;
import com.lightningpom.asset.core.usecase.CreateScriptTriggerUseCase;
import com.lightningpom.asset.core.usecase.CreateScriptUseCase;
import com.lightningpom.asset.core.usecase.DeleteScriptUseCase;
import com.lightningpom.asset.core.usecase.ListScriptRunsUseCase;
import com.lightningpom.asset.core.usecase.ListScriptTriggersUseCase;
import com.lightningpom.asset.core.usecase.ListScriptsUseCase;
import com.lightningpom.asset.core.usecase.RevokeScriptTriggerUseCase;
import com.lightningpom.asset.core.usecase.RunScriptUseCase;
import com.lightningpom.asset.core.usecase.UpdateScriptUseCase;
import com.lightningpom.asset.core.usecase.ViewCommandRunUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.DeleteDockerRegistryUseCase;
import com.lightningpom.core.usecase.ListDockerRegistriesUseCase;
import com.lightningpom.platform.controlplane.security.InternalCallers;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The script library and the private registries, as the identity service reaches them.
 *
 * <p>These rows live here, so this is the side that answers: the console's door onto the script library is
 * in the identity service, and the rows behind it are this service's. Every write goes through the same use
 * cases the console route uses, so the authorization and the audit pair are the ones this service always
 * wrote - a script created through the console is the same row as one created through any other door.
 *
 * <p>The answers carry the fields the calling service keeps, in its own names, so the caller reads the row
 * rather than a translation of it.
 */
@RestController
@RequestMapping("/internal/asset-client")
@SuppressWarnings("PMD.ExcessiveParameterList")
public class AssetClientInternalController {

    private final CreateScriptUseCase createScript;
    private final UpdateScriptUseCase updateScript;
    private final DeleteScriptUseCase deleteScript;
    private final ListScriptsUseCase listScripts;
    private final ListScriptRunsUseCase listScriptRuns;
    private final ListScriptTriggersUseCase listScriptTriggers;
    private final CreateScriptTriggerUseCase createTrigger;
    private final RevokeScriptTriggerUseCase revokeTrigger;
    private final RunScriptUseCase runScript;
    private final ViewCommandRunUseCase viewRun;
    private final CreateDockerRegistryUseCase createRegistry;
    private final ListDockerRegistriesUseCase listRegistries;
    private final DeleteDockerRegistryUseCase deleteRegistry;

    public AssetClientInternalController(
            CreateScriptUseCase createScript,
            UpdateScriptUseCase updateScript,
            DeleteScriptUseCase deleteScript,
            ListScriptsUseCase listScripts,
            ListScriptRunsUseCase listScriptRuns,
            ListScriptTriggersUseCase listScriptTriggers,
            CreateScriptTriggerUseCase createTrigger,
            RevokeScriptTriggerUseCase revokeTrigger,
            RunScriptUseCase runScript,
            ViewCommandRunUseCase viewRun,
            CreateDockerRegistryUseCase createRegistry,
            ListDockerRegistriesUseCase listRegistries,
            DeleteDockerRegistryUseCase deleteRegistry) {
        this.createScript = createScript;
        this.updateScript = updateScript;
        this.deleteScript = deleteScript;
        this.listScripts = listScripts;
        this.listScriptRuns = listScriptRuns;
        this.listScriptTriggers = listScriptTriggers;
        this.createTrigger = createTrigger;
        this.revokeTrigger = revokeTrigger;
        this.runScript = runScript;
        this.viewRun = viewRun;
        this.createRegistry = createRegistry;
        this.listRegistries = listRegistries;
        this.deleteRegistry = deleteRegistry;
    }

    /** Records a script for the caller's tenant. */
    @PostMapping("/create-script")
    public InternalApi.ScriptRecord createScript(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.ScriptContent request) {
        Principal caller = InternalCallers.principal(headers);
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        return InternalCallers.authorized(
                caller,
                () -> InternalApi.ScriptRecord.of(createScript.create(
                        caller,
                        request.name(),
                        request.description(),
                        request.body(),
                        request.kind(),
                        request.defaultArgs(),
                        now)));
    }

    /** One page of the script library, as the caller's tenant sees it. */
    @PostMapping("/page-scripts")
    public PageResult<InternalApi.ScriptRecord> pageScripts(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.PageScriptsRequest request) {
        Principal caller = InternalCallers.principal(headers);
        PageRequest page = PageRequest.of(request.current(), request.size());
        return InternalCallers.authorized(
                caller, () -> listScripts.page(caller, request.query(), page).map(InternalApi.ScriptRecord::of));
    }

    /** One script; an id from another tenant is a refusal, not an empty answer. */
    @PostMapping("/find-script")
    public InternalApi.ScriptRecord findScript(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.FindScriptRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID id = InternalCallers.uuid(request.id(), "id");
        return InternalCallers.authorized(caller, () -> InternalApi.ScriptRecord.of(listScripts.find(caller, id)));
    }

    /** Replaces a script's content, refusing a write that landed since the caller read it. */
    @PostMapping("/update-script")
    public InternalApi.ScriptRecord updateScript(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.UpdateScriptRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID id = InternalCallers.uuid(request.id(), "id");
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        Instant expected = Instant.ofEpochMilli(request.expectedUpdatedAtEpochMillis());
        return InternalCallers.authorized(
                caller,
                () -> InternalApi.ScriptRecord.of(updateScript.update(
                        caller,
                        id,
                        request.name(),
                        request.description(),
                        request.body(),
                        request.kind(),
                        request.defaultArgs(),
                        expected,
                        now)));
    }

    /** Removes a script; the answer says whether there was one to remove. */
    @PostMapping("/delete-script")
    public InternalApi.DeletedScript deleteScript(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.DeleteScriptRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID id = InternalCallers.uuid(request.id(), "id");
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        return InternalCallers.authorized(
                caller, () -> new InternalApi.DeletedScript(deleteScript.delete(caller, id, now)));
    }

    /** Starts one script run; the answer is the run id every later poll is addressed by. */
    @PostMapping("/start-script")
    public InternalApi.StartedScript startScript(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.StartScriptRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID scriptId = InternalCallers.uuid(request.scriptId(), "scriptId");
        AgentId agentId = AgentId.parse(request.agentId());
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        CommandRun run = InternalCallers.authorized(
                caller,
                () -> runScript.start(
                        caller,
                        scriptId,
                        agentId,
                        request.variables(),
                        request.secretRefs(),
                        request.timeoutMillis(),
                        now));
        return new InternalApi.StartedScript(run.id());
    }

    /** One script's execution history, newest first. */
    @PostMapping("/page-script-runs")
    public PageResult<ScriptRun> pageScriptRuns(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.PageScriptRunsRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID scriptId = InternalCallers.uuid(request.scriptId(), "scriptId");
        PageRequest page = PageRequest.of(request.current(), request.size());
        return InternalCallers.authorized(caller, () -> listScriptRuns.page(caller, scriptId, page));
    }

    /** One poll of a script run: the row as it stands and the transitions after the cursor. */
    @PostMapping("/view-script-run")
    public CommandRunView viewScriptRun(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.ViewScriptRunRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID scriptId = InternalCallers.uuid(request.scriptId(), "scriptId");
        UUID runId = InternalCallers.uuid(request.runId(), "runId");
        return InternalCallers.authorized(
                caller,
                () -> CommandRunView.of(viewRun.viewForScript(
                        caller, caller.tenant(), scriptId, runId, request.after(), request.limit())));
    }

    /** Mints one public door into a script; the plaintext token is in the answer and nowhere else. */
    @PostMapping("/create-script-trigger")
    public InternalApi.CreatedTrigger createScriptTrigger(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.CreateTriggerRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID scriptId = InternalCallers.uuid(request.scriptId(), "scriptId");
        AgentId agentId = AgentId.parse(request.agentId());
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        Instant expiresAt =
                request.expiresAtEpochMillis() == null ? null : Instant.ofEpochMilli(request.expiresAtEpochMillis());
        CreateScriptTriggerUseCase.Created created = InternalCallers.authorized(
                caller,
                () -> createTrigger.create(
                        caller,
                        scriptId,
                        request.name(),
                        agentId,
                        request.variables(),
                        request.minIntervalSeconds(),
                        expiresAt,
                        now));
        return new InternalApi.CreatedTrigger(created.trigger(), created.token());
    }

    /** The doors one script owns. */
    @PostMapping("/page-script-triggers")
    public PageResult<ScriptTrigger> pageScriptTriggers(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.PageScriptTriggersRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID scriptId = InternalCallers.uuid(request.scriptId(), "scriptId");
        PageRequest page = PageRequest.of(request.current(), request.size());
        return InternalCallers.authorized(caller, () -> listScriptTriggers.page(caller, scriptId, page));
    }

    /** Closes one door; the answer says whether this call was the one that closed it. */
    @PostMapping("/revoke-script-trigger")
    public InternalApi.RevokedTrigger revokeScriptTrigger(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.RevokeTriggerRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID scriptId = InternalCallers.uuid(request.scriptId(), "scriptId");
        UUID triggerId = InternalCallers.uuid(request.triggerId(), "triggerId");
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        RevokeScriptTriggerUseCase.Revoked revoked =
                InternalCallers.authorized(caller, () -> revokeTrigger.revoke(caller, scriptId, triggerId, now));
        return new InternalApi.RevokedTrigger(revoked.id(), revoked.revoked());
    }

    /** Records one private registry and seals its credential. */
    @PostMapping("/create-docker-registry")
    public DockerRegistry createDockerRegistry(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.CreateDockerRegistryRequest request) {
        Principal caller = InternalCallers.principal(headers);
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        return InternalCallers.authorized(
                caller,
                () -> createRegistry.create(
                        caller, caller.tenant(), request.host(), request.username(), request.secret(), now));
    }

    /** One page of the private registries; the sealed credential rides along as the row stores it. */
    @PostMapping("/page-docker-registries")
    public PageResult<DockerRegistry> pageDockerRegistries(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.PageDockerRegistriesRequest request) {
        Principal caller = InternalCallers.principal(headers);
        PageRequest page = PageRequest.of(request.current(), request.size());
        return InternalCallers.authorized(caller, () -> listRegistries.page(caller, caller.tenant(), page));
    }

    /** Removes one registry; the row is gone whether or not the caller can read it back. */
    @PostMapping("/delete-docker-registry")
    public void deleteDockerRegistry(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.DeleteRegistryRequest request) {
        Principal caller = InternalCallers.principal(headers);
        UUID id = InternalCallers.uuid(request.id(), "id");
        Instant now = Instant.ofEpochMilli(request.nowEpochMillis());
        InternalCallers.authorized(caller, () -> {
            deleteRegistry.delete(caller, caller.tenant(), id, now);
            return null;
        });
    }
}
