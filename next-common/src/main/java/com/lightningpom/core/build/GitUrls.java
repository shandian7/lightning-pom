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
package com.lightningpom.core.build;

import java.util.Locale;

/**
 * The one shape a repository URL may take before it becomes a key in a tenant's table and the address a
 * build clones. Two spellings are accepted - the https form and the scp-like ssh form - because those are
 * what a hosted forge hands an operator to copy. Credentials are deliberately not expressible: a URL that
 * carries a user info segment is refused, because the row, not the URL, is where a credential lives.
 */
public final class GitUrls {

    public static final int MAX_CHARS = 512;

    private GitUrls() {}

    /**
     * Validates and normalizes one URL. The scheme and host are lower-cased (neither is case-sensitive);
     * the path keeps its case, because repository paths on the forge are, and an ssh user keeps its case,
     * because SSH names are case-sensitive - the same rule the scp form has always applied.
     */
    public static String require(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("a repository url is required");
        }
        String trimmed = url.trim();
        if (trimmed.length() > MAX_CHARS) {
            throw new IllegalArgumentException("a repository url is at most " + MAX_CHARS + " characters");
        }
        if (trimmed.matches("https://[^/]+/\\S+")) {
            return normalizeHttps(trimmed);
        }
        if (trimmed.matches("ssh://\\S+")) {
            return normalizeSshUrl(trimmed);
        }
        if (trimmed.matches("[A-Za-z0-9._-]+@[A-Za-z0-9.-]+:\\S+")) {
            return normalizeScp(trimmed);
        }
        throw new IllegalArgumentException(
                "a repository url is an https URL or an ssh spelling (ssh:// or git@host:path),"
                        + " without embedded credentials");
    }

    private static String normalizeHttps(String url) {
        if (url.matches("https://[^/@]+:[^/@]*@.*")) {
            throw new IllegalArgumentException(
                    "a repository url does not carry credentials - record them on the repository row instead");
        }
        int afterScheme = "https://".length();
        int slash = url.indexOf('/', afterScheme);
        String host = url.substring(afterScheme, slash).toLowerCase(Locale.ROOT);
        if (host.contains("@")) {
            throw new IllegalArgumentException(
                    "a repository url does not carry credentials - record them on the repository row instead");
        }
        return "https://" + host + url.substring(slash);
    }

    private static String normalizeSshUrl(String url) {
        int afterScheme = "ssh://".length();
        int slash = url.indexOf('/', afterScheme);
        if (slash < 0) {
            throw new IllegalArgumentException("an ssh repository url names a host and a path");
        }
        String authority = url.substring(afterScheme, slash);
        String host = authority;
        int at = authority.lastIndexOf('@');
        if (at >= 0) {
            // ssh://git@host/path is a user for the transport, not a credential; keep it, but the host
            // itself still normalizes so the same repository spelled twice lands on one row. The user keeps
            // its case too, and for the same reason the scp form keeps it: SSH names are case-sensitive, so
            // Git@ and git@ are two different login identities and lower-casing one of them silently points
            // the clone at an account that may not exist.
            //
            // A colon in the user info is the one shape that is a credential rather than a login:
            // ssh://user:password@host/path would otherwise be stored on the row, copied into the audit
            // detail and handed to the runner as the clone address. The repository row is the only place a
            // secret may live, so this spelling is refused like the https userinfo form.
            if (authority.substring(0, at).contains(":")) {
                throw new IllegalArgumentException(
                        "a repository url does not carry credentials - record them on the repository row instead");
            }
            host = authority.substring(at + 1);
        }
        if (host.isEmpty() || host.contains(":") && !host.matches(".+:\\d{1,5}")) {
            throw new IllegalArgumentException("an ssh repository url names a host and a path");
        }
        String user = at >= 0 ? authority.substring(0, at + 1) : "";
        return "ssh://" + user + host.toLowerCase(Locale.ROOT) + url.substring(slash);
    }

    private static String normalizeScp(String url) {
        int at = url.indexOf('@');
        int colon = url.indexOf(':', at);
        String host = url.substring(at + 1, colon).toLowerCase(Locale.ROOT);
        return url.substring(0, at + 1) + host + url.substring(colon);
    }
}
