package com.lightningpom.identity.controlplane.controller;

import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.RotateCredentialKeysUseCase;
import com.lightningpom.core.usecase.ViewCredentialKeyringUseCase;
import java.time.Clock;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The platform credential keyring: what versions are active and how many rows still need each one.
 *
 * <p>Rotation is an owner-level platform action. It re-seals every row of the sealed credential tables to the
 * keyring's active version in one transaction owned by this service, and the read surface reports the
 * per-version row counts so the operator can decide when an old key may leave the ring.
 */
@RestController
@RequestMapping("/api/v1/platform/credentials/keyring")
public class CredentialKeyringController {

    private final ViewCredentialKeyringUseCase viewKeyring;
    private final RotateCredentialKeysUseCase rotateKeys;
    private final Clock clock;

    public CredentialKeyringController(
            ViewCredentialKeyringUseCase viewKeyring, RotateCredentialKeysUseCase rotateKeys, Clock clock) {
        this.viewKeyring = viewKeyring;
        this.rotateKeys = rotateKeys;
        this.clock = clock;
    }

    @GetMapping
    public ViewCredentialKeyringUseCase.KeyringView view(@AuthenticationPrincipal Principal caller) {
        return viewKeyring.view(caller);
    }

    @PostMapping("/rotate")
    public RotateCredentialKeysUseCase.Rotation rotate(
            @AuthenticationPrincipal Principal caller, @RequestBody RotateRequest body) {
        boolean confirm = body != null && Boolean.TRUE.equals(body.confirm());
        int expected = body == null || body.expectedVersion() == null ? -1 : body.expectedVersion();
        return rotateKeys.rotate(caller, confirm, expected, clock.instant());
    }

    public record RotateRequest(Boolean confirm, Integer expectedVersion) {}
}
