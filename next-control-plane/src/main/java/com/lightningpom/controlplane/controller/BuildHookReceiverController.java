package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.error.ErrorView;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildConfig;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.BuildHook;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.BuildHookSignature;
import com.lightningpom.core.build.BuildHookStore;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.usecase.StartBuildRunUseCase;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public webhook door. It has no session: the caller proves itself with the hook's own secret, signed over
 * the timestamp and the body it sent.
 *
 * <p>A configuration without a hook answers 404 exactly like one that does not exist - whether a door is
 * installed is not something an unauthenticated caller may learn by knocking. A delivery that fails the
 * signature or the time window answers 401 with a reason the sender's operator can act on; nothing about the
 * secret leaves this method.
 *
 * <p>A delivery is not audited as its own event: firing the door starts a run, and the run's event is the one
 * evidence the chain keeps. The actor on that event is the door, not a user who was never there.
 */
@RestController
@RequestMapping("/api/v1/build-hooks/{configId}")
public class BuildHookReceiverController {

    private final BuildConfigStore configs;
    private final BuildHookStore hooks;
    private final BuildHookCipher cipher;
    private final StartBuildRunUseCase start;
    private final Clock clock;

    public BuildHookReceiverController(
            BuildConfigStore configs,
            BuildHookStore hooks,
            BuildHookCipher cipher,
            StartBuildRunUseCase start,
            Clock clock) {
        this.configs = configs;
        this.hooks = hooks;
        this.cipher = cipher;
        this.start = start;
        this.clock = clock;
    }

    @PostMapping
    public ResponseEntity<?> receive(
            @PathVariable String configId,
            @RequestHeader(value = "X-LightningPom-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-LightningPom-Signature", required = false) String signature,
            @RequestBody(required = false) String body) {
        Optional<UUID> id = uuid(configId);
        if (id.isEmpty()) {
            return notFound();
        }
        BuildConfig config = configs.findById(id.get()).orElse(null);
        if (config == null) {
            return notFound();
        }
        BuildHook hook = hooks.find(config.tenant(), config.id()).orElse(null);
        if (hook == null) {
            return notFound();
        }
        try {
            BuildHookSignature.verify(cipher.open(hook.secret()), timestamp, signature, body, clock.instant());
        } catch (IllegalArgumentException rejected) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new ErrorView(rejected.getMessage(), "BUILD_HOOK_REJECTED"));
        }
        TenantId tenant = config.tenant();
        BuildRun run = start.startFromHook(tenant, config.id(), clock.instant());
        return ResponseEntity.accepted().body(new HookAccepted(run.id()));
    }

    private static Optional<UUID> uuid(String value) {
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static ResponseEntity<ErrorView> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorView("no build hook answers at this address", "NOT_FOUND"));
    }

    /** The same 202 a manual start answers with, under a name the contract can key distinctly. */
    public record HookAccepted(UUID runId) {}
}
