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
package com.lightningpom.system.controlplane.controller;

import com.lightningpom.core.security.Principal;
import com.lightningpom.system.controlplane.application.SystemCertificateService;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Platform certificate inventory. The private half never leaves the service. */
@RestController
@RequestMapping(path = "/api/v1/system/certificates")
public class SystemCertificateController {

    private final SystemCertificateService certificates;

    private final Clock clock;

    public SystemCertificateController(SystemCertificateService certificates, Clock clock) {
        this.certificates = certificates;
        this.clock = clock;
    }

    @GetMapping
    public List<SystemCertificateService.CertificateView> list() {
        return certificates.list(clock.instant());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SystemCertificateService.CertificateView create(
            @AuthenticationPrincipal Principal caller, @RequestBody CreateCertificateBody body) {
        return certificates.create(
                caller.id(), body.name(), body.purpose(), body.certificatePem(), body.privateKeyPem(), clock.instant());
    }

    @DeleteMapping(path = "/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        certificates.delete(caller.id(), id, clock.instant());
    }

    public record CreateCertificateBody(String name, String purpose, String certificatePem, String privateKeyPem) {}
}
