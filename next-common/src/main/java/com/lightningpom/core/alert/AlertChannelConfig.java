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
package com.lightningpom.core.alert;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Objects;

/**
 * What one channel opens to. The record is sealed inside the credential envelope as a whole, because an email
 * password and a webhook URL both contain material that must not come back from a read.
 *
 * <p>Validation here is shape only: a host, a port, a URL. Whether a webhook may reach its address is the
 * outbound policy's decision, made at send time, not something a stored row can freeze.
 */
public sealed interface AlertChannelConfig permits AlertChannelConfig.Email, AlertChannelConfig.Webhook {

    AlertChannelKind kind();

    /** The non-secret part of the config a list may show: a host, never the path or query. */
    String endpointHint();

    int MAX_HOST_CHARS = 253;
    int MAX_TEXT_CHARS = 512;
    int MAX_URL_CHARS = 2048;
    int MAX_SECRET_CHARS = 4096;
    int MIN_TIMEOUT_MILLIS = 1000;
    int MAX_TIMEOUT_MILLIS = 30000;

    record Email(
            String host,
            int port,
            String username,
            String password,
            String fromAddress,
            String fromName,
            String toAddress,
            Security security,
            int timeoutMillis)
            implements AlertChannelConfig {

        public Email {
            requireHost(host);
            requirePort(port);
            bounded("username", username, MAX_TEXT_CHARS, true);
            bounded("password", password, MAX_SECRET_CHARS, true);
            if (fromAddress == null || fromAddress.isBlank() || !fromAddress.contains("@")) {
                throw new IllegalArgumentException("an email channel needs a from address");
            }
            bounded("fromAddress", fromAddress, MAX_TEXT_CHARS, false);
            bounded("fromName", fromName, MAX_TEXT_CHARS, true);
            if (toAddress == null || toAddress.isBlank() || !toAddress.contains("@")) {
                throw new IllegalArgumentException("an email channel needs a recipient address");
            }
            bounded("toAddress", toAddress, MAX_TEXT_CHARS, false);
            Objects.requireNonNull(security, "security");
            requireTimeout(timeoutMillis);
        }

        @Override
        public AlertChannelKind kind() {
            return AlertChannelKind.EMAIL;
        }

        @Override
        public String endpointHint() {
            return host + ":" + port;
        }

        @Override
        public String toString() {
            return "Email[redacted, host=" + host + ", port=" + port + ", security=" + security + "]";
        }
    }

    record Webhook(String url, AlertChannelProvider provider, String signingSecret, int timeoutMillis)
            implements AlertChannelConfig {

        public Webhook {
            requireUrl(url);
            Objects.requireNonNull(provider, "provider");
            bounded("signingSecret", signingSecret, MAX_SECRET_CHARS, true);
            if (provider == AlertChannelProvider.GENERIC && (signingSecret == null || signingSecret.isEmpty())) {
                throw new IllegalArgumentException("a generic webhook needs a signing secret");
            }
            requireTimeout(timeoutMillis);
        }

        @Override
        public AlertChannelKind kind() {
            return AlertChannelKind.WEBHOOK;
        }

        @Override
        public String endpointHint() {
            return URI.create(url).getHost();
        }

        @Override
        public String toString() {
            return "Webhook[redacted, provider=" + provider + ", host=" + endpointHint() + "]";
        }
    }

    enum Security {
        NONE,
        STARTTLS,
        TLS
    }

    static void requireHost(String host) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("a channel host is required");
        }
        if (host.length() > MAX_HOST_CHARS) {
            throw new IllegalArgumentException("a channel host is at most " + MAX_HOST_CHARS + " characters");
        }
        if (host.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("a channel host must not contain whitespace");
        }
    }

    static void requirePort(int port) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("a channel port must be 1 to 65535");
        }
    }

    static void requireTimeout(int timeoutMillis) {
        if (timeoutMillis < MIN_TIMEOUT_MILLIS || timeoutMillis > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException(
                    "a channel timeout must be " + MIN_TIMEOUT_MILLIS + " to " + MAX_TIMEOUT_MILLIS + " ms");
        }
    }

    static void requireUrl(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("a webhook url is required");
        }
        if (url.length() > MAX_URL_CHARS) {
            throw new IllegalArgumentException("a webhook url is at most " + MAX_URL_CHARS + " characters");
        }
        URI parsed;
        try {
            parsed = new URI(url);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("a webhook url is not a URI", e);
        }
        requireHttpOrHttps(parsed);
        requireUrlHost(parsed);
        requireNoCredentialsOrFragment(parsed);
    }

    private static void requireHttpOrHttps(URI parsed) {
        String scheme = parsed.getScheme();
        if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("a webhook url must be http or https");
        }
    }

    private static void requireUrlHost(URI parsed) {
        if (parsed.getHost() == null || parsed.getHost().isBlank()) {
            throw new IllegalArgumentException("a webhook url needs a host");
        }
    }

    private static void requireNoCredentialsOrFragment(URI parsed) {
        if (parsed.getUserInfo() != null) {
            throw new IllegalArgumentException("a webhook url must not carry credentials");
        }
        if (parsed.getFragment() != null) {
            throw new IllegalArgumentException("a webhook url must not carry a fragment");
        }
    }

    /** Shared by the nested channel records; package-private so nestmate calls stay visible to static analysis. */
    static void bounded(String field, String value, int max, boolean nullable) {
        if (value == null || value.isEmpty()) {
            if (!nullable) {
                throw new IllegalArgumentException(field + " is required");
            }
            return;
        }
        if (value.length() > max) {
            throw new IllegalArgumentException(field + " is at most " + max + " characters");
        }
    }
}
