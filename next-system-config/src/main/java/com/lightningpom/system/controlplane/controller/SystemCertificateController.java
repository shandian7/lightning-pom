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
