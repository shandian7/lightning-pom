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
package com.lightningpom.system.controlplane.application;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.system.SystemCertificate;
import com.lightningpom.core.system.SystemCertificateStore;
import com.lightningpom.system.core.system.SystemCertificateKey;
import com.lightningpom.system.core.system.SystemCertificateUnavailableException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Certificate inventory: parse an X.509 certificate and its PKCS#8 private key, prove the pair matches, seal
 * both under an independent key, and expose only the certificate half. Expiry is a view computed at read time,
 * never a stored status that goes stale.
 */
public final class SystemCertificateService {

    public static final String CREATE_ACTION = "system.certificate.create";
    public static final String DELETE_ACTION = "system.certificate.delete";

    private static final Duration SOON = Duration.ofDays(30);

    private final SystemCertificateStore store;
    private final SystemCertificateKey key;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public SystemCertificateService(
            SystemCertificateStore store, SystemCertificateKey key, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.store = store;
        this.key = key;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public List<CertificateView> list(Instant now) {
        requirePlatformAdmin();
        requireKey();
        return store.list().stream().map(row -> view(row, now)).toList();
    }

    public CertificateView create(
            String actor, String name, String purpose, String certificatePem, String privateKeyPem, Instant now) {
        requirePlatformAdmin();
        requireKey();
        if (name == null || name.isBlank() || name.length() > 128) {
            throw new IllegalArgumentException("certificate name must be 1 to 128 characters");
        }
        if (purpose == null || purpose.isBlank() || purpose.length() > 64) {
            throw new IllegalArgumentException("certificate purpose must be 1 to 64 characters");
        }
        Parsed parsed = parse(certificatePem, privateKeyPem);
        byte[] keyBytes = key.bytes();
        SystemCertificate row = new SystemCertificate(
                UUID.randomUUID(),
                name.trim(),
                purpose.trim(),
                parsed.certificate.getNotBefore().toInstant(),
                parsed.certificate.getNotAfter().toInstant(),
                parsed.fingerprint,
                Base64.getEncoder()
                        .encodeToString(
                                SystemSecretBox.seal(certificatePem.getBytes(StandardCharsets.UTF_8), keyBytes)),
                Base64.getEncoder()
                        .encodeToString(SystemSecretBox.seal(privateKeyPem.getBytes(StandardCharsets.UTF_8), keyBytes)),
                true,
                actor,
                now,
                actor,
                now);
        unitOfWork.run(() -> {
            store.create(row);
            audit.append(AuditEvent.of(
                    TenantId.STANDALONE,
                    actor,
                    CREATE_ACTION,
                    AuditTargets.SYSTEM_CERTIFICATE + row.id(),
                    AuditDetails.of("fingerprint", row.fingerprint().substring(0, 12)),
                    now));
        });
        return view(row, now);
    }

    public void delete(String actor, UUID id, Instant now) {
        requirePlatformAdmin();
        SystemCertificate row = store.find(id).orElseThrow(() -> new IllegalArgumentException("no certificate " + id));
        unitOfWork.run(() -> {
            store.delete(id);
            audit.append(AuditEvent.of(
                    TenantId.STANDALONE,
                    actor,
                    DELETE_ACTION,
                    AuditTargets.SYSTEM_CERTIFICATE + id,
                    AuditDetails.of("fingerprint", row.fingerprint().substring(0, 12)),
                    now));
        });
    }

    private CertificateView view(SystemCertificate row, Instant now) {
        String pem = new String(
                SystemSecretBox.open(Base64.getDecoder().decode(row.sealedCertificate()), key.bytes()),
                StandardCharsets.UTF_8);
        SystemCertificate.Expiry expiry;
        if (!now.isBefore(row.notAfter())) {
            expiry = SystemCertificate.Expiry.EXPIRED;
        } else if (!now.plus(SOON).isBefore(row.notAfter())) {
            expiry = SystemCertificate.Expiry.EXPIRING_SOON;
        } else {
            expiry = SystemCertificate.Expiry.VALID;
        }
        return new CertificateView(
                row.id(),
                row.name(),
                row.purpose(),
                row.notBefore(),
                row.notAfter(),
                row.fingerprint(),
                expiry,
                pem,
                row.enabled(),
                row.createdBy(),
                row.createdAt());
    }

    private static Parsed parse(String certificatePem, String privateKeyPem) {
        if (certificatePem == null || privateKeyPem == null) {
            throw new IllegalArgumentException("both the certificate PEM and the private key PEM are required");
        }
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            X509Certificate certificate = (X509Certificate) factory.generateCertificate(
                    new ByteArrayInputStream(certificatePem.getBytes(StandardCharsets.UTF_8)));
            byte[] der = Base64.getDecoder()
                    .decode(privateKeyPem.replaceAll("-----[^-]+-----", "").replaceAll("\\s", ""));
            PrivateKey privateKey = null;
            for (String algorithm : List.of("RSA", "EC", "Ed25519")) {
                try {
                    privateKey = KeyFactory.getInstance(algorithm).generatePrivate(new PKCS8EncodedKeySpec(der));
                    break;
                } catch (GeneralSecurityException bestEffortFailure) {
                    // try the next family

                    System.getLogger(SystemCertificateService.class.getName())
                            .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
                }
            }
            if (privateKey == null) {
                throw new IllegalArgumentException("the private key is not a PKCS#8 RSA, EC or Ed25519 key");
            }
            if (!matches(certificate, privateKey)) {
                throw new IllegalArgumentException("the private key does not match the certificate");
            }
            String fingerprint = HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
            return new Parsed(certificate, fingerprint);
        } catch (CertificateException | NoSuchAlgorithmException e) {
            throw new IllegalArgumentException("the certificate or key cannot be parsed", e);
        }
    }

    private static boolean matches(X509Certificate certificate, PrivateKey privateKey) {
        String signatureAlgorithm = switch (privateKey.getAlgorithm()) {
            case "RSA" -> "SHA256withRSA";
            case "EC" -> "SHA256withECDSA";
            case "Ed25519" -> "Ed25519";
            default -> null;
        };
        if (signatureAlgorithm == null) {
            return false;
        }
        try {
            byte[] challenge = "lightningpom-certificate-match".getBytes(StandardCharsets.US_ASCII);
            Signature signer = Signature.getInstance(signatureAlgorithm);
            signer.initSign(privateKey);
            signer.update(challenge);
            byte[] signed = signer.sign();
            Signature verifier = Signature.getInstance(signatureAlgorithm);
            verifier.initVerify(certificate.getPublicKey());
            verifier.update(challenge);
            return verifier.verify(signed);
        } catch (GeneralSecurityException _) {
            return false;
        }
    }

    private void requirePlatformAdmin() {
        var snapshot = PermissionContext.current();
        if (snapshot == null || !snapshot.platformAdmin()) {
            throw new AuthorizationException("only a platform administrator may read or write certificates");
        }
    }

    private void requireKey() {
        if (key == null) {
            throw new SystemCertificateUnavailableException("lightningpom.system.certificate-key is not configured");
        }
    }

    private record Parsed(X509Certificate certificate, String fingerprint) {}

    public record CertificateView(
            UUID id,
            String name,
            String purpose,
            Instant notBefore,
            Instant notAfter,
            String fingerprint,
            SystemCertificate.Expiry expiry,
            String certificatePem,
            boolean enabled,
            String createdBy,
            Instant createdAt) {}
}
