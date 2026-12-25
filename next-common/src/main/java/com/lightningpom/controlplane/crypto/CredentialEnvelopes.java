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
package com.lightningpom.controlplane.crypto;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.GitCredentials;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.mcp.McpServerSecretCipher;
import com.lightningpom.core.variable.TenantVariableCipher;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * The platform credential envelopes, keyed by the deployment's {@link CredentialKeyring}.
 *
 * <p>Rotation has to open and re-seal every sealed table, so the format markers and encodings live in one
 * place that both the owning service and the rotation pass read. An unknown shape fails closed rather than
 * being guessed into a value, because an older build could only have written the shape it knew.
 */
public final class CredentialEnvelopes {

    private CredentialEnvelopes() {}

    /** The asset half of the shared envelope: a password or a key pair in a versioned string. */
    public static final class AssetSecret implements AssetSecretCipher {

        private final AesGcmBox box;

        public AssetSecret(CredentialKeyring keys) {
            this.box = new AesGcmBox(keys, "asset credential");
        }

        @Override
        public SealedSecret seal(AssetCredentials credentials) {
            return box.seal(encode(credentials));
        }

        @Override
        public AssetCredentials open(SealedSecret sealed) {
            return decode(box.open(sealed));
        }

        private static String encode(AssetCredentials credentials) {
            if (credentials.authType() == AssetAuthType.PASSWORD) {
                return "P:" + base64(credentials.password());
            }
            return "K:" + base64(credentials.passphrase() == null ? "" : credentials.passphrase()) + ":"
                    + base64(credentials.privateKey());
        }

        private static AssetCredentials decode(String plain) {
            if (plain.startsWith("P:")) {
                return AssetCredentials.password(utf8(plain.substring(2)));
            }
            if (plain.startsWith("K:")) {
                int split = plain.indexOf(':', 2);
                if (split < 0) {
                    throw new IllegalStateException("the stored key credential is malformed");
                }
                return AssetCredentials.privateKey(utf8(plain.substring(split + 1)), utf8(plain.substring(2, split)));
            }
            throw new IllegalStateException("the stored credential is not in a shape this build knows");
        }

        private static String base64(String value) {
            return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
        }

        private static String utf8(String value) {
            return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
        }
    }

    /** The registry half of the shared envelope: a versioned pair of base64 fields. */
    public static final class DockerRegistry implements DockerRegistryCipher {

        private static final String SHAPE = "R1:";

        private final AesGcmBox box;

        public DockerRegistry(CredentialKeyring keys) {
            this.box = new AesGcmBox(keys, "registry credential");
        }

        @Override
        public SealedSecret seal(DockerRegistryCredentials credentials) {
            return box.seal(SHAPE + base64(credentials.username()) + ":" + base64(credentials.secret()));
        }

        @Override
        public DockerRegistryCredentials open(SealedSecret sealed) {
            String plain = box.open(sealed);
            if (!plain.startsWith(SHAPE)) {
                throw new IllegalStateException("the stored registry credential is not in a shape this build knows");
            }
            int split = plain.indexOf(':', SHAPE.length());
            if (split < 0) {
                throw new IllegalStateException("the stored registry credential is malformed");
            }
            try {
                return new DockerRegistryCredentials(
                        utf8(plain.substring(SHAPE.length(), split)), utf8(plain.substring(split + 1)));
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("the stored registry credential is malformed", e);
            }
        }

        private static String base64(String value) {
            return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
        }

        private static String utf8(String value) {
            return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
        }
    }

    /** A tenant variable's value in the shared envelope. */
    public static final class TenantVariable implements TenantVariableCipher {

        private final AesGcmBox box;

        public TenantVariable(CredentialKeyring keys) {
            this.box = new AesGcmBox(keys, "tenant variable");
        }

        @Override
        public SealedSecret seal(String plaintext) {
            return box.seal(plaintext);
        }

        @Override
        public String open(SealedSecret sealed) {
            return box.open(sealed);
        }
    }

    /** The hook secret in the shared envelope: one versioned base64 field. */
    public static final class BuildHook implements BuildHookCipher {

        private static final String SHAPE = "H1:";

        private final AesGcmBox box;

        public BuildHook(CredentialKeyring keys) {
            this.box = new AesGcmBox(keys, "build hook secret");
        }

        @Override
        public SealedSecret seal(String secret) {
            return box.seal(SHAPE + Base64.getEncoder().encodeToString(secret.getBytes(StandardCharsets.UTF_8)));
        }

        @Override
        public String open(SealedSecret sealed) {
            String plain = box.open(sealed);
            if (!plain.startsWith(SHAPE)) {
                throw new IllegalStateException("the stored hook secret is not in a shape this build knows");
            }
            return new String(Base64.getDecoder().decode(plain.substring(SHAPE.length())), StandardCharsets.UTF_8);
        }
    }

    /** The repository half of the shared envelope: base64 username, password and private key. */
    public static final class GitRepository implements GitRepositoryCipher {

        private static final String SHAPE = "G1:";

        private final AesGcmBox box;

        public GitRepository(CredentialKeyring keys) {
            this.box = new AesGcmBox(keys, "repository credential");
        }

        @Override
        public SealedSecret seal(GitCredentials credentials) {
            String password = credentials.password() == null ? "" : base64(credentials.password());
            String key = credentials.privateKey() == null ? "" : base64(credentials.privateKey());
            return box.seal(SHAPE + base64(credentials.username()) + ":" + password + ":" + key);
        }

        @Override
        public GitCredentials open(SealedSecret sealed) {
            String plain = box.open(sealed);
            if (!plain.startsWith(SHAPE)) {
                throw new IllegalStateException("the stored repository credential is not in a shape this build knows");
            }
            String[] parts = plain.substring(SHAPE.length()).split(":", -1);
            if (parts.length != 3) {
                throw new IllegalStateException("the stored repository credential is malformed");
            }
            try {
                return new GitCredentials(utf8(parts[0]), utf8OrEmpty(parts[1]), utf8OrEmpty(parts[2]));
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("the stored repository credential is malformed", e);
            }
        }

        private static String base64(String value) {
            return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
        }

        private static String utf8(String value) {
            return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
        }

        private static String utf8OrEmpty(String value) {
            return value.isEmpty() ? null : new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
        }
    }

    /** The alert-channel half of the shared envelope. */
    public static final class AlertChannel implements AlertChannelCipher {

        private static final String SHAPE = "A1";

        private final AesGcmBox box;

        public AlertChannel(CredentialKeyring keys) {
            this.box = new AesGcmBox(keys, "alert channel");
        }

        @Override
        public SealedSecret seal(AlertChannelConfig config) {
            return switch (config) {
                case AlertChannelConfig.Email email ->
                    box.seal(join(
                            SHAPE,
                            "EMAIL",
                            b64(email.host()),
                            Integer.toString(email.port()),
                            b64(email.username()),
                            b64(email.password()),
                            b64(email.fromAddress()),
                            b64(email.fromName()),
                            b64(email.toAddress()),
                            email.security().name(),
                            Integer.toString(email.timeoutMillis())));
                case AlertChannelConfig.Webhook webhook ->
                    box.seal(join(
                            SHAPE,
                            "WEBHOOK",
                            b64(webhook.url()),
                            webhook.provider().name(),
                            b64(webhook.signingSecret()),
                            Integer.toString(webhook.timeoutMillis())));
            };
        }

        @Override
        public AlertChannelConfig open(SealedSecret sealed) {
            String plain = box.open(sealed);
            String[] parts = plain.split("\\|", -1);
            if (parts.length < 2 || !SHAPE.equals(parts[0])) {
                throw new IllegalStateException("the stored alert channel is not in a shape this build knows");
            }
            try {
                return switch (parts[1]) {
                    case "EMAIL" -> {
                        if (parts.length != 11) {
                            throw new IllegalStateException("the stored email channel is malformed");
                        }
                        yield new AlertChannelConfig.Email(
                                text(parts[2]),
                                Integer.parseInt(parts[3]),
                                text(parts[4]),
                                text(parts[5]),
                                text(parts[6]),
                                text(parts[7]),
                                text(parts[8]),
                                AlertChannelConfig.Security.valueOf(parts[9]),
                                Integer.parseInt(parts[10]));
                    }
                    case "WEBHOOK" -> {
                        if (parts.length != 6) {
                            throw new IllegalStateException("the stored webhook channel is malformed");
                        }
                        yield new AlertChannelConfig.Webhook(
                                text(parts[2]),
                                AlertChannelProvider.valueOf(parts[3]),
                                text(parts[4]),
                                Integer.parseInt(parts[5]));
                    }
                    default -> throw new IllegalStateException("the stored alert channel kind is unknown");
                };
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("the stored alert channel is malformed", e);
            }
        }

        private static String join(String... fields) {
            return String.join("|", fields);
        }

        private static String b64(String value) {
            return value == null || value.isEmpty()
                    ? ""
                    : Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
        }

        private static String text(String value) {
            return value.isEmpty() ? null : new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
        }
    }

    /** Encrypted header JSON on an outbound MCP server, bound to its tenant and server id. */
    public static final class McpServer implements McpServerSecretCipher {

        private final AesGcmBox box;

        public McpServer(CredentialKeyring keys) {
            this.box = new AesGcmBox(keys, "MCP server headers");
        }

        @Override
        public SealedSecret seal(TenantId tenant, String serverId, String headerJson) {
            return box.seal(headerJson.getBytes(StandardCharsets.UTF_8), aad(tenant, serverId));
        }

        @Override
        public String open(TenantId tenant, String serverId, SealedSecret secret) {
            return new String(box.openBytes(secret, aad(tenant, serverId)), StandardCharsets.UTF_8);
        }

        private static byte[] aad(TenantId tenant, String serverId) {
            return ("mcp-server/" + tenant.value() + "/" + serverId).getBytes(StandardCharsets.UTF_8);
        }
    }
}
