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
