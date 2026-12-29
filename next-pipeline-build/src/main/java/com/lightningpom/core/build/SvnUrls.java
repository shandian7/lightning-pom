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

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;

/**
 * The shape an SVN repository URL may take before it becomes a key and the address a build checks out.
 *
 * <p>The schemes are the ones the system {@code svn} client can reach without a local file: http(s), svn and
 * svn+ssh. A URL never carries a password; the row's envelope is the only credential store. An ssh login name
 * rides in the URL for the same transport reason git's scp form does, but a colon in the user-info is refused
 * because that is a password spelling.
 */
public final class SvnUrls {

    public static final int MAX_CHARS = 512;

    private static final Set<String> SCHEMES = Set.of("http", "https", "svn", "svn+ssh");

    private SvnUrls() {}

    public static String require(String url) {
        String trimmed = requireTrimmed(url);
        URI parsed = parse(trimmed);
        String scheme = requireScheme(parsed);
        requireNoCredentials(parsed, scheme);
        if (parsed.getRawQuery() != null || parsed.getRawFragment() != null) {
            throw new IllegalArgumentException("an svn repository url cannot carry a query or fragment");
        }
        return canonical(scheme, parsed);
    }

    private static String requireTrimmed(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("an svn repository url is required");
        }
        String trimmed = url.trim();
        if (trimmed.length() > MAX_CHARS) {
            throw new IllegalArgumentException("an svn repository url is at most " + MAX_CHARS + " characters");
        }
        if (trimmed.chars().anyMatch(Character::isWhitespace) || trimmed.contains("\\")) {
            throw new IllegalArgumentException("an svn repository url cannot contain whitespace or backslashes");
        }
        return trimmed;
    }

    private static URI parse(String trimmed) {
        try {
            return new URI(trimmed);
        } catch (URISyntaxException malformed) {
            throw new IllegalArgumentException("an svn repository url is not a valid URL", malformed);
        }
    }

    private static String requireScheme(URI parsed) {
        String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
        if (!SCHEMES.contains(scheme)) {
            throw new IllegalArgumentException("an svn repository url uses http, https, svn or svn+ssh");
        }
        if (parsed.getHost() == null || parsed.getHost().isBlank()) {
            throw new IllegalArgumentException("an svn repository url names a host");
        }
        return scheme;
    }

    private static void requireNoCredentials(URI parsed, String scheme) {
        if (parsed.getRawUserInfo() != null
                && (!scheme.equals("svn+ssh") || parsed.getRawUserInfo().contains(":"))) {
            throw new IllegalArgumentException(
                    "an svn repository url does not carry credentials - record them on the repository row instead");
        }
    }

    private static String canonical(String scheme, URI parsed) {
        String user = parsed.getRawUserInfo() == null ? "" : parsed.getRawUserInfo() + "@";
        String path = parsed.getRawPath() == null ? "" : parsed.getRawPath();
        return scheme + "://" + user + parsed.getHost().toLowerCase(Locale.ROOT)
                + (parsed.getPort() < 0 ? "" : ":" + parsed.getPort()) + path;
    }
}
