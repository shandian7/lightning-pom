package com.lightningpom.controlplane.controller;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.identity.UserDirectory;
import com.lightningpom.core.script.Script;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.CreateScriptTriggerUseCase;
import com.lightningpom.core.usecase.CreateScriptUseCase;
import com.lightningpom.core.usecase.DeleteScriptUseCase;
import com.lightningpom.core.usecase.ListScriptRunsUseCase;
import com.lightningpom.core.usecase.ListScriptTriggersUseCase;
import com.lightningpom.core.usecase.ListScriptsUseCase;
import com.lightningpom.core.usecase.RevokeScriptTriggerUseCase;
import com.lightningpom.core.usecase.RunScriptUseCase;
import com.lightningpom.core.usecase.UpdateScriptUseCase;
import com.lightningpom.core.usecase.ViewCommandRunUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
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
 */
@RestController
@RequestMapping("/api/v1/scripts")
public class ScriptController {

    private final CreateScriptUseCase create;
    private final ListScriptsUseCase read;
    private final UpdateScriptUseCase update;
    private final DeleteScriptUseCase delete;
    private final RunScriptUseCase run;
    private final ListScriptRunsUseCase history;
    private final ViewCommandRunUseCase viewRun;
    private final CreateScriptTriggerUseCase newTrigger;
    private final ListScriptTriggersUseCase triggerList;
    private final RevokeScriptTriggerUseCase closeTrigger;

    private final Clock clock;
    private final UserDirectory users;

    public ScriptController(
            CreateScriptUseCase create,
            ListScriptsUseCase read,
            UpdateScriptUseCase update,
            DeleteScriptUseCase delete,
            RunScriptUseCase run,
            ListScriptRunsUseCase history,
            ViewCommandRunUseCase viewRun,
            CreateScriptTriggerUseCase newTrigger,
            ListScriptTriggersUseCase triggerList,
            RevokeScriptTriggerUseCase closeTrigger,
            Clock clock,
            UserDirectory users) {
        this.create = create;
        this.read = read;
        this.update = update;
        this.delete = delete;
        this.run = run;
        this.history = history;
        this.viewRun = viewRun;
        this.newTrigger = newTrigger;
        this.triggerList = triggerList;
        this.closeTrigger = closeTrigger;
        this.clock = clock;
        this.users = users;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ScriptView create(@AuthenticationPrincipal Principal caller, @RequestBody ScriptRequest body) {
        Script script = create.create(
                caller,
                body.name(),
                body.description(),
                body.body(),
                body.kind(),
                body.defaultArgs(),
                clock.instant());
        return ScriptView.of(script, namesOf(script));
    }

    @GetMapping
    public PageResult<ScriptView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size,
            @RequestParam(name = "q", required = false) String query) {
        PageResult<Script> page = read.page(caller, query, PageRequest.of(current, size));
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
        Script script = read.find(caller, id);
        return ScriptView.of(script, namesOf(script));
    }

    /** The readable names behind this script's two actor ids, in one read. */
    private Map<String, String> namesOf(Script script) {
        return users.namesOf(List.of(script.createdBy(), script.updatedBy()));
    }

    /**
     * The caller sends the {@code updatedAt} it read, and a write that landed in between is refused rather
     * than overwriting it. The snapshot is required: without it the optimistic check would have nothing to
     * compare against and would silently become last-write-wins.
     */
    @PutMapping("/{id}")
    public ScriptView update(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID id, @RequestBody ScriptUpdateRequest body) {
        Script script = update.update(
                caller,
                id,
                body.name(),
                body.description(),
                body.body(),
                body.kind(),
                body.defaultArgs(),
                Instant.ofEpochMilli(body.expectedUpdatedAtEpochMillis()),
                clock.instant());
        return ScriptView.of(script, namesOf(script));
    }

    @DeleteMapping("/{id}")
    public DeleteView delete(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        boolean deleted = delete.delete(caller, id, clock.instant());
        return new DeleteView(id.toString(), deleted);
    }

    /**
     * Starts one script run. The answer is 202 with the run id: the body is expanded and credentials are
     * opened on this thread, but the wait for the machine is not. Poll {@code GET .../runs/{runId}}.
     */
    @PostMapping("/{id}/run")
    public ResponseEntity<CommandRunAccepted> run(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID id, @RequestBody ScriptRunRequest body) {
        if (body.agentId() == null || body.agentId().isBlank()) {
            throw new IllegalArgumentException("agentId is required");
        }
        var run = this.run.start(
                caller,
                id,
                AgentId.parse(body.agentId()),
                body.variables(),
                body.secretRefs(),
                body.timeoutMillis(),
                clock.instant());
        return ResponseEntity.accepted().body(new CommandRunAccepted(run.id()));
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
        return CommandRunView.of(
                viewRun.viewForScript(caller, caller.tenant(), id, Uuids.commandRun(runId), after, limit));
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
        return history.page(caller, id, PageRequest.of(current, size)).map(ScriptRunView::of);
    }

    /**
     * Mints one public door into this script (M15-4). The plaintext token is in the answer and nowhere else:
     * the row keeps its SHA-256 and an eight-character prefix, so a later read cannot reproduce it. The target
     * and the variables are fixed here rather than per request, which is what keeps the public route from
     * becoming an arbitrary command channel.
     */
    @PostMapping("/{id}/triggers")
    @ResponseStatus(HttpStatus.CREATED)
    public ScriptTriggerCreatedView createTrigger(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID id, @RequestBody ScriptTriggerRequest body) {
        if (body.name() == null || body.name().isBlank()) {
            throw new IllegalArgumentException("name is required");
        }
        if (body.agentId() == null || body.agentId().isBlank()) {
            throw new IllegalArgumentException("agentId is required");
        }
        var created = newTrigger.create(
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
        return triggerList
                .page(caller, id, PageRequest.of(current, size))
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
        var revoked = closeTrigger.revoke(caller, id, triggerId, clock.instant());
        return new ScriptTriggerRevokedView(revoked.id().toString(), revoked.revoked());
    }

    public record ScriptRequest(String name, String description, String body, ScriptKind kind, String defaultArgs) {}

    public record ScriptUpdateRequest(
            String name,
            String description,
            String body,
            ScriptKind kind,
            String defaultArgs,
            long expectedUpdatedAtEpochMillis) {}

    /** The readable names ride beside their ids; one is absent when no account answers, and the console keeps the id. */
    public record ScriptView(
            String id,
            String name,
            String description,
            String body,
            ScriptKind kind,
            String defaultArgs,
            long createdAtEpochMillis,
            String createdBy,
            String createdByName,
            long updatedAtEpochMillis,
            String updatedBy,
            String updatedByName) {

        static ScriptView of(Script script, Map<String, String> names) {
            return new ScriptView(
                    script.id().toString(),
                    script.name(),
                    script.description(),
                    script.body(),
                    script.kind(),
                    script.defaultArgs(),
                    script.createdAt().toEpochMilli(),
                    script.createdBy(),
                    names.get(script.createdBy()),
                    script.updatedAt().toEpochMilli(),
                    script.updatedBy(),
                    names.get(script.updatedBy()));
        }
    }

    public record ScriptRunRequest(
            String agentId, Map<String, String> variables, Map<String, String> secretRefs, Long timeoutMillis) {}

    /** What the history keeps: the command id is the handle the abort and instruction routes understand. */
    public record ScriptRunView(
            String id,
            String agentId,
            String commandId,
            String actor,
            long startedAtEpochMillis,
            Integer exitCode,
            String status) {

        static ScriptRunView of(ScriptRun run) {
            return new ScriptRunView(
                    run.id().toString(),
                    run.agentId().toString(),
                    run.commandId(),
                    run.actor(),
                    run.startedAt().toEpochMilli(),
                    run.exitCode(),
                    run.status().name());
        }
    }

    public record DeleteView(String id, boolean deleted) {}

    /**
     * A trigger's write shape. There is no token field: the platform mints it, and a caller that could choose
     * one would be choosing a credential. {@code variables} is the fixed parameter set, plaintext by design.
     */
    public record ScriptTriggerRequest(
            String name,
            String agentId,
            Map<String, String> variables,
            Integer minIntervalSeconds,
            Long expiresAtEpochMillis) {}

    /** What a list row shows: the prefix, the target, the state and the last use. Never the token. */
    public record ScriptTriggerView(
            String id,
            String name,
            String tokenPrefix,
            String agentId,
            int variables,
            int minIntervalSeconds,
            Long expiresAtEpochMillis,
            Long revokedAtEpochMillis,
            Long lastUsedAtEpochMillis,
            long createdAtEpochMillis,
            String createdBy,
            String state) {

        static ScriptTriggerView of(ScriptTrigger trigger, Instant now) {
            return new ScriptTriggerView(
                    trigger.id().toString(),
                    trigger.name(),
                    trigger.tokenPrefix(),
                    trigger.agentId().toString(),
                    trigger.variables().size(),
                    trigger.minIntervalSeconds(),
                    ViewTimes.epochMilli(trigger.expiresAt()),
                    ViewTimes.epochMilli(trigger.revokedAt()),
                    ViewTimes.epochMilli(trigger.lastUsedAt()),
                    trigger.createdAt().toEpochMilli(),
                    trigger.createdBy(),
                    trigger.stateAt(now));
        }
    }

    /** The one answer that carries the plaintext. Everything after this reads the prefix only. */
    public record ScriptTriggerCreatedView(ScriptTriggerView trigger, String token) {}

    /** {@code revoked} is false when this call found the door already closed, not when it failed. */
    public record ScriptTriggerRevokedView(String id, boolean revoked) {}
}
