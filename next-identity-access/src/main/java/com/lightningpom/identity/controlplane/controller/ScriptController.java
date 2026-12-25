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
package com.lightningpom.identity.controlplane.controller;

import com.lightningpom.controlplane.controller.CommandRunAccepted;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.client.AssetClient;
import com.lightningpom.identity.client.CommandRunView;
import com.lightningpom.identity.client.CreatedTrigger;
import com.lightningpom.identity.client.RevokedTrigger;
import com.lightningpom.identity.client.ScriptRecord;
import com.lightningpom.identity.core.identity.UserDirectory;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The script library: a tenant's saved scripts, readable by the monitoring role and writable by those who
 * may run things.
 *
 * <p>The body is returned as stored. It carries no secret by construction — injection happens at run time
 * from the credential envelope, so a read of this route cannot leak a credential even though it returns
 * everything an operator wrote.
 *
 * <p>Running a script is a separate route and a separate slice: it reuses the command channel, so it inherits
 * cross-instance abort and the running mirror rather than inventing a second execution path.
 *
 * <p>The rows themselves live in the asset-operations service, which owns the scripts and authorizes every
 * write to them; this route is the console's door onto them, and {@link AssetClient} is that door's other
 * side.
 */
@RestController
@RequestMapping("/api/v1/scripts")
public class ScriptController {

    private final AssetClient assets;

    private final Clock clock;
    private final UserDirectory users;

    public ScriptController(AssetClient assets, Clock clock, UserDirectory users) {
        this.assets = assets;
        this.clock = clock;
        this.users = users;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ScriptView create(@AuthenticationPrincipal Principal caller, @RequestBody ScriptRequest body) {
        ScriptRecord script = assets.createScript(
                caller, body.name(), body.description(), body.body(), body.kind(), body.defaultArgs(), clock.instant());
        return ScriptView.of(script, ScriptApiSupport.namesOf(users, script));
    }

    @GetMapping
    public PageResult<ScriptView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size,
            @RequestParam(name = "q", required = false) String query) {
        PageResult<ScriptRecord> page = assets.pageScripts(caller, query, PageRequest.of(current, size));
        Map<String, String> names = users.namesOf(page.records().stream()
                .<String>mapMulti((script, target) -> {
                    target.accept(script.createdBy());
                    target.accept(script.updatedBy());
                })
                .toList());
        return page.map(script -> ScriptView.of(script, names));
    }

    @GetMapping("/{id}")
    public ScriptView find(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        ScriptRecord script = assets.findScript(caller, id);
        return ScriptView.of(script, ScriptApiSupport.namesOf(users, script));
    }

    /**
     * The caller sends the {@code updatedAt} it read, and a write that landed in between is refused rather
     * than overwriting it. The snapshot is required: without it the optimistic check would have nothing to
     * compare against and would silently become last-write-wins.
     */
    @PutMapping("/{id}")
    public ScriptView update(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID id, @RequestBody ScriptUpdateRequest body) {
        ScriptRecord script = assets.updateScript(
                caller,
                id,
                body.name(),
                body.description(),
                body.body(),
                body.kind(),
                body.defaultArgs(),
                Instant.ofEpochMilli(body.expectedUpdatedAtEpochMillis()),
                clock.instant());
        return ScriptView.of(script, ScriptApiSupport.namesOf(users, script));
    }

    @DeleteMapping("/{id}")
    public DeleteView delete(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        boolean deleted = assets.deleteScript(caller, id, clock.instant());
        return new DeleteView(id.toString(), deleted);
    }

    /**
     * Starts one script run. The answer is 202 with the run id: the body is expanded and credentials are
     * opened on this thread, but the wait for the machine is not. Poll {@code GET .../runs/{runId}}.
     */
    @PostMapping("/{id}/run")
    public ResponseEntity<CommandRunAccepted> run(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID id, @RequestBody ScriptRunRequest body) {
        ScriptApiSupport.requireAgentId(body.agentId());
        UUID runId = assets.startScript(
                caller,
                id,
                AgentId.parse(body.agentId()),
                body.variables(),
                body.secretRefs(),
                body.timeoutMillis(),
                clock.instant());
        return ResponseEntity.accepted().body(new CommandRunAccepted(runId));
    }

    /**
     * One poll of a script run. The row is shared with command runs, so the same digest summary and the
     * same six states apply; the script's own history row is appended when the dispatch finishes.
     */
    @GetMapping("/{id}/runs/{runId}")
    public CommandRunView viewRun(
            @AuthenticationPrincipal Principal caller,
            @PathVariable UUID id,
            @PathVariable String runId,
            @RequestParam(defaultValue = "0") long after,
            @RequestParam(defaultValue = "100") int limit) {
        return assets.viewScriptRun(caller, id, Uuids.commandRun(runId), after, limit);
    }

    /**
     * One script's execution history, newest first. Readable by the monitoring role; an id from another
     * tenant is a 404, not an empty list.
     */
    @GetMapping("/{id}/runs")
    public PageResult<ScriptRunView> runs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable UUID id,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return assets.pageScriptRuns(caller, id, PageRequest.of(current, size)).map(ScriptRunView::of);
    }

    /**
     * Mints one public door into this script. The plaintext token is in the answer and nowhere else:
     * the row keeps its SHA-256 and an eight-character prefix, so a later read cannot reproduce it. The target
     * and the variables are fixed here rather than per request, which is what keeps the public route from
     * becoming an arbitrary command channel.
     */
    @PostMapping("/{id}/triggers")
    @ResponseStatus(HttpStatus.CREATED)
    public ScriptTriggerCreatedView createTrigger(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID id, @RequestBody ScriptTriggerRequest body) {
        ScriptApiSupport.requireName(body.name());
        ScriptApiSupport.requireAgentId(body.agentId());
        CreatedTrigger created = assets.createScriptTrigger(
                caller,
                id,
                body.name(),
                AgentId.parse(body.agentId()),
                body.variables(),
                body.minIntervalSeconds(),
                body.expiresAtEpochMillis() == null ? null : Instant.ofEpochMilli(body.expiresAtEpochMillis()),
                clock.instant());
        return new ScriptTriggerCreatedView(ScriptTriggerView.of(created.trigger(), clock.instant()), created.token());
    }

    /** The doors this script owns. The prefix identifies a row; it cannot be used to walk through one. */
    @GetMapping("/{id}/triggers")
    public PageResult<ScriptTriggerView> triggers(
            @AuthenticationPrincipal Principal caller,
            @PathVariable UUID id,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        Instant now = clock.instant();
        return assets.pageScriptTriggers(caller, id, PageRequest.of(current, size))
                .map(trigger -> ScriptTriggerView.of(trigger, now));
    }

    /**
     * Closes one door. The answer carries whether this call was the one that closed it, so a console can say
     * "closed" from "already closed" without a second read; a revoked row stays as the evidence that the door
     * existed.
     */
    @DeleteMapping("/{id}/triggers/{triggerId}")
    public ScriptTriggerRevokedView revokeTrigger(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID id, @PathVariable UUID triggerId) {
        RevokedTrigger revoked = assets.revokeScriptTrigger(caller, id, triggerId, clock.instant());
        return new ScriptTriggerRevokedView(revoked.id().toString(), revoked.revoked());
    }
}
