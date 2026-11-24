package com.lightningpom.controlplane.controller;

import com.lightningpom.core.usecase.RunScriptTriggerUseCase;
import java.time.Clock;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public door into a stored script (M15-4). It has no session: the caller proves itself with the trigger's
 * own token, and the row that token resolves to names the script, the machine and the fixed parameters.
 *
 * <p>The route body carries nothing. A caller cannot choose a target or a variable, so a leaked token can start
 * exactly one script on exactly one machine - never an arbitrary command. That is the difference between this
 * door and the interactive run route, and it is why the body is ignored rather than merged.
 *
 * <p>The answer is 202 with the run id, the same shape a manual start gives: the platform has accepted the
 * request and the machine has not finished. Polling stays on the authenticated route, because the token has no
 * read reach.
 */
@RestController
@RequestMapping("/api/v1/script-triggers")
public class ScriptTriggerReceiverController {

    private final RunScriptTriggerUseCase run;

    private final Clock clock;

    public ScriptTriggerReceiverController(RunScriptTriggerUseCase run, Clock clock) {
        this.run = run;
        this.clock = clock;
    }

    @PostMapping("/run")
    public ResponseEntity<TriggerAccepted> run(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        var triggered = run.run(bearer(authorization), clock.instant());
        return ResponseEntity.accepted()
                .body(new TriggerAccepted(
                        triggered.scriptId().toString(),
                        triggered.agentId().toString(),
                        triggered.runId().toString()));
    }

    /**
     * The one header spelling this door accepts. A missing header, another scheme and an empty value all arrive
     * at the use case as "no token", which is the same 401 an unknown token gets - the caller learns nothing
     * about which part of its request was wrong.
     */
    private static String bearer(String authorization) {
        String prefix = "Bearer ";
        if (authorization == null || authorization.length() <= prefix.length()) {
            return null;
        }
        if (!authorization.regionMatches(true, 0, prefix, 0, prefix.length())) {
            return null;
        }
        String token = authorization.substring(prefix.length()).trim();
        return token.isEmpty() ? null : token;
    }

    /** The same three ids a manual start leads with, under a name the contract can key distinctly. */
    public record TriggerAccepted(String scriptId, String agentId, String runId) {}
}
