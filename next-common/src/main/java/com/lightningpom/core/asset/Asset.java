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
package com.lightningpom.core.asset;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One SSH host an operator has recorded for a tenant.
 *
 * <p>The tenant is a component of the identity, not an attribute a query may forget: every store
 * method takes it, the same shape the audit chain uses. The secret is a {@link SealedSecret}; no
 * method on this record returns the plaintext, and the record's own {@code toString} redacts it.
 *
 * <p>The host key fingerprint starts {@code null} ("never seen") and is pinned by the first probe
 * that reaches the host. A pinned fingerprint is compared before authentication on every later
 * connection, so a changed host key is refused rather than silently accepted.
 */
public record Asset(
        UUID id,
        TenantId tenant,
        String name,
        String host,
        int port,
        String username,
        AssetAuthType authType,
        SealedSecret secret,
        String hostKeyFingerprint,
        String remark,
        Instant createdAt,
        String createdBy,
        Instant updatedAt,
        String updatedBy) {

    public static final int MAX_NAME_CHARS = 128;
    public static final int MAX_HOST_CHARS = 255;
    public static final int MAX_USERNAME_CHARS = 128;
    public static final int MAX_REMARK_CHARS = 512;
    public static final int MAX_FINGERPRINT_CHARS = 128;
    public static final String FINGERPRINT_PREFIX = "SHA-256:";

    public Asset {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(authType, "authType");
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(updatedAt, "updatedAt");
        Objects.requireNonNull(updatedBy, "updatedBy");
        name = requireText(name, "name", MAX_NAME_CHARS);
        host = requireText(host, "host", MAX_HOST_CHARS);
        if (host.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("a host must not contain whitespace");
        }
        username = requireText(username, "username", MAX_USERNAME_CHARS);
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("port must be between 1 and 65535, not " + port);
        }
        if (remark != null && remark.length() > MAX_REMARK_CHARS) {
            throw new IllegalArgumentException("remark is longer than " + MAX_REMARK_CHARS + " characters");
        }
        if (hostKeyFingerprint != null) {
            if (!hostKeyFingerprint.startsWith(FINGERPRINT_PREFIX)
                    || hostKeyFingerprint.length() > MAX_FINGERPRINT_CHARS) {
                throw new IllegalArgumentException("a host key fingerprint must start with " + FINGERPRINT_PREFIX
                        + " and stay within " + MAX_FINGERPRINT_CHARS + " characters");
            }
        }
    }

    public Asset withDetails(
            String name, String host, int port, String username, String remark, Instant at, String by) {
        return new Asset(
                id,
                tenant,
                name,
                host,
                port,
                username,
                authType,
                secret,
                hostKeyFingerprint,
                remark,
                createdAt,
                createdBy,
                at,
                by);
    }

    public Asset withSecret(AssetAuthType authType, SealedSecret secret, Instant at, String by) {
        return new Asset(
                id,
                tenant,
                name,
                host,
                port,
                username,
                authType,
                secret,
                hostKeyFingerprint,
                remark,
                createdAt,
                createdBy,
                at,
                by);
    }

    public Asset pinHostKey(String fingerprint, Instant at, String by) {
        return new Asset(
                id,
                tenant,
                name,
                host,
                port,
                username,
                authType,
                secret,
                fingerprint,
                remark,
                createdAt,
                createdBy,
                at,
                by);
    }

    public Asset clearHostKey(Instant at, String by) {
        return new Asset(
                id, tenant, name, host, port, username, authType, secret, null, remark, createdAt, createdBy, at, by);
    }

    /**
     * The readable facts an audit row may carry. Deliberately not {@code toString}: the record's own
     * string also redacts the secret, but this method is what the writers call, and it cannot grow a
     * credential by accident.
     */
    public String auditDetail() {
        return AuditDetails.of("name", name, "host", host, "port", port, "auth", authType);
    }

    private static String requireText(String value, String field, int max) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        String trimmed = value.trim();
        if (trimmed.length() > max) {
            throw new IllegalArgumentException(field + " is longer than " + max + " characters");
        }
        return trimmed;
    }
}
