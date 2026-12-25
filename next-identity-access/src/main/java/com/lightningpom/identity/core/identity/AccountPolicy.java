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
package com.lightningpom.identity.core.identity;

import java.util.UUID;

/**
 * What a usable login name, password and display name are, defined once for the whole deployment.
 *
 * <p>Two doors create accounts now: the bootstrap runner that makes the first one on an empty install, and the
 * use case an operator calls to make the next. If each held its own rules, the two would drift the way the old
 * LightningPom's per-module validators did — a name accepted at boot and rejected over HTTP, or worse, a weak password
 * accepted over HTTP because the boot path was the stricter one. The rules therefore live here; what differs
 * between the two doors is only how a refusal is reported, because the runner returns an outcome while a
 * request has to answer with a reason a caller can act on.
 */
public final class AccountPolicy {

    public static final int MIN_PASSWORD_LENGTH = 12;
    public static final int MIN_LOGIN_LENGTH = 3;
    public static final int MAX_LOGIN_LENGTH = 64;

    /**
     * The width both display-name columns declare ({@code tenant.display_name} and {@code app_user.display_name}
     * are each {@code VARCHAR(128)}, in both dialects). It is one constant because it is one rule — the name a
     * person is shown by — and because MySQL counts characters here, not bytes: measured 2026-11-05, a 128-character
     * Chinese name is stored whole on a real server while a 200-character one is refused outright, with the
     * account row and its chain event both rolled back.
     *
     * <p>Comparing {@link String#length()} against it is conservative rather than exact: a name of astral
     * characters counts two units each in Java and one in the column, so the longest name this refuses is
     * shorter than the longest the column would have held. Refusing earlier is the safe direction; a check in
     * code points could only ever let through what the column then rejects.
     */
    public static final int MAX_DISPLAY_NAME_CHARS = 128;

    private AccountPolicy() {}

    /**
     * Letters, digits, and the three separators that survive being pasted into a shell, a config file and a
     * URL path at once. A leading separator is refused because a login name that begins with one is usually a
     * copy-paste artifact, and an account nobody can type by hand is an account that gets reset. A name whose
     * shape <em>is</em> a canonical account id is refused because the audit chain spells its targets in two id
     * spaces — {@code user/<account id>} and {@code user/<login name>} — and a name living in both would let
     * one account be read as the other; the canonical test is a round-trip, since {@code UUID.fromString} also
     * accepts short-group hex forms ({@code 1-2-3-4-5}) that no written id ever uses and that stay allowed.
     */
    public static boolean validLoginName(String loginName) {
        if (loginName == null || loginName.length() < MIN_LOGIN_LENGTH || loginName.length() > MAX_LOGIN_LENGTH) {
            return false;
        }
        try {
            if (UUID.fromString(loginName).toString().equals(loginName)) {
                return false;
            }
        } catch (IllegalArgumentException notAUuid) {
            // the expected shape for a login name

            System.getLogger(AccountPolicy.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", notAUuid);
        }
        for (int i = 0; i < loginName.length(); i++) {
            char c = loginName.charAt(i);
            boolean letterOrDigit = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
            if (!letterOrDigit && c != '-' && c != '_' && c != '.') {
                return false;
            }
        }
        return Character.isLetterOrDigit(loginName.charAt(0));
    }

    public static boolean weakPassword(char[] password) {
        return password == null || password.length < MIN_PASSWORD_LENGTH;
    }

    /**
     * The rule spelled out for whoever is being refused. Phrasing lives here too: two doors with two
     * wordings of the same rule is how an operator learns to distrust the message.
     */
    public static String loginNameRules() {
        return "a login name is " + MIN_LOGIN_LENGTH + "-" + MAX_LOGIN_LENGTH
                + " characters of letters, digits, '.', '-' or '_', starting with a letter or digit,"
                + " and cannot look like an account id";
    }
}
