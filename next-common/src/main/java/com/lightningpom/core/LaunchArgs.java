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
package com.lightningpom.core;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The three argument helpers the agent and the build runner share at startup.
 *
 * <p>Both executables are told where the control plane is, which identity to use and where to keep it, through
 * the same {@code --name=value} / {@code --flag} vocabulary and the same environment fallbacks. Parsing those
 * words, choosing the first of two present values and deciding whether a {@code ws://} host is local are not
 * agent facts or runner facts - they are properties of the launch convention the two programs advertise. They
 * lived as byte-identical private methods in both settings records until the clone inventory named them; one
 * copy is now the definition, so a change to what counts as loopback cannot reach one executable and miss the
 * other.
 *
 * <p>{@link #isLoopback(URI)} is the gate that lets an unencrypted {@code ws://} link exist at all. A {@code null}
 * host is treated as loopback because a URI such as {@code ws:///path} names no remote machine to eavesdrop on;
 * the loopback literals are compared case-insensitively for the host name but exactly for the numeric addresses,
 * which is how both callers behaved before this extraction.
 */
public final class LaunchArgs {

    private LaunchArgs() {}

    /** Whether the URI's host is the local machine, so a plain ws link cannot expose a private key off-box. */
    public static boolean isLoopback(URI uri) {
        String host = uri.getHost();
        return host == null || "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "::1".equals(host);
    }

    /** The {@code --key=value} and bare {@code --flag} words, in order, with the last value winning. */
    public static Map<String, String> parse(String[] args) {
        Map<String, String> options = new LinkedHashMap<>();
        for (String arg : args) {
            int separator = arg.indexOf('=');
            if (separator > 0) {
                options.put(arg.substring(0, separator), arg.substring(separator + 1));
            } else if (arg.startsWith("--")) {
                options.put(arg, "");
            }
        }
        return options;
    }

    /** The first value that was actually supplied, so an absent flag falls through to its environment default. */
    public static String firstPresent(String first, String second) {
        return first != null ? first : second;
    }
}
