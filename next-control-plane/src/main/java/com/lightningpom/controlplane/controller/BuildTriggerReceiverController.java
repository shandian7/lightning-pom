package com.lightningpom.controlplane.controller;

import com.lightningpom.core.usecase.RunBuildTriggerUseCase;
import java.time.Clock;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public door a CI job calls (P2#17): {@code POST /api/v1/build-triggers/run} with an Authorization bearer
 * token. No session, no CSRF, and no body - the token names exactly one build configuration, so a leaked token
 * can start that one build and nothing else.
 *
 * <p>The answer is 202 with the run id, the same shape a manual start gives: accepted, not finished. Polling
 * stays on the authenticated route, because the token has no read reach.
 */
@RestController
@RequestMapping("/api/v1/build-triggers")
public class BuildTriggerReceiverController {

    private final RunBuildTriggerUseCase run;
    private final Clock clock;

    public BuildTriggerReceiverController(RunBuildTriggerUseCase run, Clock clock) {
        this.run = run;
        this.clock = clock;
    }

    @PostMapping("/run")
    public ResponseEntity<BuildTriggerAccepted> run(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        var started = run.run(bearer(authorization), clock.instant());
        return ResponseEntity.accepted()
                .body(new BuildTriggerAccepted(started.id().toString()));
    }

    /**
     * The one header spelling this door accepts. A missing header, another scheme and an empty value all arrive
     * at the use case as "no token", which is the same 401 an unknown token gets.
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

    /** The one id a CI job needs: enough to correlate its own logs with the console. */
    public record BuildTriggerAccepted(String runId) {}
}
