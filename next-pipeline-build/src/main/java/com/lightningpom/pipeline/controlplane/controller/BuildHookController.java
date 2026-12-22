package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.usecase.ConfigureBuildHookUseCase;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The operator's side of a webhook door: set (or rotate) its secret, or clear it. Neither answer carries the
 * secret back - once it is sealed, the plaintext exists only in the caller's own password manager.
 */
@RestController
@RequestMapping("/api/v1/build-configs/{configId}/hook")
public class BuildHookController {

    private final ConfigureBuildHookUseCase hooks;
    private final Clock clock;

    public BuildHookController(ConfigureBuildHookUseCase hooks, Clock clock) {
        this.hooks = hooks;
        this.clock = clock;
    }

    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void set(
            @AuthenticationPrincipal Principal caller, @PathVariable String configId, @RequestBody SecretBody body) {
        hooks.set(
                caller,
                caller.tenant(),
                Uuids.repository(configId),
                body == null ? null : body.secret(),
                clock.instant());
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clear(@AuthenticationPrincipal Principal caller, @PathVariable String configId) {
        hooks.clear(caller, caller.tenant(), Uuids.repository(configId), clock.instant());
    }

    public record SecretBody(String secret) {}
}
