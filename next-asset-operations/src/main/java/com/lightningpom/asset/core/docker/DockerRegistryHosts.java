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
package com.lightningpom.asset.core.docker;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The one shape a registry host may take before it becomes a key in a tenant's table and a lookup on every
 * pull. Docker treats the first path component as a registry only when it contains a dot, a colon or is
 * {@code localhost}; this bound is narrower: host name (or IPv4) with an optional port, nothing else.
 */
public final class DockerRegistryHosts {

    public static final int MAX_CHARS = 255;

    /** A TCP port is 16 bits; the pattern's five digits alone would still admit values up to 99999. */
    private static final int MAX_PORT = 65535;

    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?(:[0-9]{1,5})?");

    private DockerRegistryHosts() {}

    public static String require(String host) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("a registry host is required");
        }
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > MAX_CHARS) {
            throw new IllegalArgumentException("a registry host is at most " + MAX_CHARS + " characters");
        }
        if (!HOST.matcher(normalized).matches()) {
            throw new IllegalArgumentException(
                    "a registry host is a host name or address with an optional" + " port, without a scheme or a path");
        }
        // The pattern admits up to five digits, but a port is a 16-bit number. Without this a host like
        // "registry.example.com:99999" is stored as a key and later handed to the HTTP client, which
        // rejects it far from the operator's input with an opaque URI error.
        int colon = normalized.lastIndexOf(':');
        if (colon >= 0) {
            int port = Integer.parseInt(normalized.substring(colon + 1));
            if (port < 1 || port > MAX_PORT) {
                throw new IllegalArgumentException("a registry host port is between 1 and " + MAX_PORT);
            }
        }
        return normalized;
    }
}
