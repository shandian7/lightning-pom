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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildHook;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.BuildHookStore;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildHookSignature;
import com.lightningpom.pipeline.core.usecase.StartBuildRunUseCase;
import com.lightningpom.platform.controlplane.error.ErrorView;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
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
    private final TenantStore tenants;
    private final Clock clock;

    public BuildHookReceiverController(
            BuildConfigStore configs,
            BuildHookStore hooks,
            BuildHookCipher cipher,
            StartBuildRunUseCase start,
            TenantStore tenants,
            Clock clock) {
        this.configs = configs;
        this.hooks = hooks;
        this.cipher = cipher;
        this.start = start;
        this.tenants = tenants;
        this.clock = clock;
    }

    @PostMapping
    public ResponseEntity<?> receive(
            @PathVariable String configId,
            @RequestHeader(value = "X-LightningPom-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-LightningPom-Signature", required = false) String signature,
            @RequestHeader(value = "X-LightningPom-Event-Id", required = false) String eventId,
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
        // A suspended tenant's anonymous doors close with the rest of it. The answer is the same 404 an
        // unknown address gives, so a caller cannot learn that a hook exists behind a paused tenant.
        if (tenants.statusOf(tenant) == TenantStatus.SUSPENDED) {
            return notFound();
        }
        // The signature proves who sent this, not that they sent it once. The claim below is what makes a
        // replay inside the five-minute window lose instead of starting a second build.
        String idempotencyKey = idempotencyKey(config.id(), eventId, timestamp, body);
        if (!hooks.reserveRequest(
                tenant, config.id(), idempotencyKey, Long.parseLong(timestamp.trim()), sha256(body), clock.instant())) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new ErrorView(
                            "this delivery was already accepted; the same event does not build twice",
                            "BUILD_HOOK_REPLAYED"));
        }
        BuildRun run;
        try {
            run = start.startFromHook(tenant, config.id(), clock.instant());
        } catch (RuntimeException notStarted) {
            // Nothing was built, so the claim must go back: the sender's retry is the first attempt, not a
            // replay, and refusing it would lose the build entirely.
            hooks.releaseRequest(tenant, config.id(), idempotencyKey);
            return Failures.rethrow(notStarted);
        }
        return ResponseEntity.accepted().body(new HookAccepted(run.id()));
    }

    /**
     * The delivery's own identity. A sender that names its event gets that name; one that does not is
     * identified by the signed timestamp and the body digest, which together are what the signature covers.
     * Hashing the pair with the configuration keeps one configuration's keys from colliding with another's.
     */
    private static String idempotencyKey(UUID configId, String eventId, String timestamp, String body) {
        String eventKey = eventId == null || eventId.isBlank() ? timestamp.trim() + ":" + sha256(body) : eventId.trim();
        return "hook:" + sha256(configId + ":" + eventKey);
    }

    private static String sha256(String body) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((body == null ? "" : body).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException absent) {
            throw new IllegalStateException("SHA-256 is not available in this JVM", absent);
        }
    }

    private static Optional<UUID> uuid(String value) {
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException _) {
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
