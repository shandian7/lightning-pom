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

import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * The alert-channel half of the shared envelope. The plaintext is a versioned, base64-delimited field list
 * rather than a serialized object: a row sealed by an older build can only be read as the fields that build
 * wrote, and an unknown shape fails closed instead of being guessed into a config.
 */
public final class AesGcmAlertChannelCipher implements AlertChannelCipher {

    private static final String SHAPE = "A1";

    private final AesGcmBox box;

    public AesGcmAlertChannelCipher(CredentialKeyring keys) {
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
