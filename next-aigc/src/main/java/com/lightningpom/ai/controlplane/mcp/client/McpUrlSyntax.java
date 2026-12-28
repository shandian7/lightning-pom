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
package com.lightningpom.ai.controlplane.mcp.client;

import java.net.URI;

/** Pure URL syntax and character-hygiene checks for {@link McpNetworkGuard}; never performs DNS. */
final class McpUrlSyntax {

    private McpUrlSyntax() {}

    static URI parse(String rawUrl, int maxUrlLength) {
        if (rawUrl == null) {
            throw McpAddressRules.blocked();
        }
        String value = rawUrl.strip();
        if (value.isEmpty() || value.length() > maxUrlLength) {
            throw McpAddressRules.blocked();
        }
        if (hasControlCharacter(rawUrl) || hasIllegalCharacter(value)) {
            throw McpAddressRules.blocked();
        }
        return parseAbsolute(value);
    }

    private static boolean hasControlCharacter(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasIllegalCharacter(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' || Character.isISOControl(c) || Character.isWhitespace(c)) {
                return true;
            }
        }
        return false;
    }

    private static URI parseAbsolute(String value) {
        try {
            URI uri = URI.create(value);
            if (!uri.isAbsolute() || uri.isOpaque() || uri.getHost() == null) {
                throw McpAddressRules.blocked();
            }
            return uri;
        } catch (IllegalArgumentException failure) {
            throw McpAddressRules.blocked();
        }
    }

    static boolean hasForbiddenComponents(URI uri) {
        return uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null;
    }

    static boolean authorityClean(String rawAuthority) {
        return rawAuthority != null && !rawAuthority.isBlank() && rawAuthority.indexOf('%') < 0;
    }

    /** Rejects encoded control characters and encoded authority separators anywhere in the URL. */
    static boolean rawCharactersClean(String raw) {
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' || Character.isISOControl(c) || Character.isWhitespace(c)) {
                return false;
            }
            if (c == '%' && i + 2 < raw.length()) {
                if (!escapeClean(raw, i)) {
                    return false;
                }
                i += 2;
            }
        }
        return true;
    }

    private static boolean escapeClean(String raw, int percentIndex) {
        int high = Character.digit(raw.charAt(percentIndex + 1), 16);
        int low = Character.digit(raw.charAt(percentIndex + 2), 16);
        if (high < 0 || low < 0) {
            return false;
        }
        int decoded = (high << 4) | low;
        return decoded >= 0x20 && decoded != 0x7f && decoded != '\\';
    }
}
