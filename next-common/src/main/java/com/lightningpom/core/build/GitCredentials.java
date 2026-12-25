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

/**
 * What a repository row opens to: a username and one of the two secrets a forge accepts - an access token
 * or password for https, or a private key for ssh. At least one secret is required; a row with neither
 * would clone nothing and authenticate nothing. The record exists so the secrets have one shape on their
 * way from the sealed column to a clone, and so a log line that printed it cannot print them.
 */
public record GitCredentials(String username, String password, String privateKey) {

    /**
     * The ceilings a forged row has to pass, enforced here where the values are sealed rather than at a
     * route that may not be the only writer. The username matches the column it lands in; the secrets are
     * bounded at what a forge credential actually is - a password a person can type or a token an operator
     * pastes, a PEM block at sixty-four kibibytes - because the request body's own ceiling is two hundred
     * and fifty-six megabytes, and a two-hundred-megabyte "private key" would otherwise be sealed, stored
     * and decrypted forever.
     */
    public static final int MAX_USERNAME_CHARS = 128;

    public static final int MAX_PASSWORD_CHARS = 4_096;
    public static final int MAX_PRIVATE_KEY_CHARS = 65_536;

    public GitCredentials {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("repository credentials need a username");
        }
        if (username.length() > MAX_USERNAME_CHARS) {
            throw new IllegalArgumentException(
                    "a repository username is at most " + MAX_USERNAME_CHARS + " characters, got " + username.length());
        }
        boolean hasPassword = password != null && !password.isEmpty();
        boolean hasKey = privateKey != null && !privateKey.isEmpty();
        if (!hasPassword && !hasKey) {
            throw new IllegalArgumentException("repository credentials need a password or a private key");
        }
        if (hasPassword && hasKey) {
            throw new IllegalArgumentException(
                    "repository credentials carry one secret: a password or a private key, not both");
        }
        if (hasPassword && password.length() > MAX_PASSWORD_CHARS) {
            throw new IllegalArgumentException(
                    "a repository password is at most " + MAX_PASSWORD_CHARS + " characters, got " + password.length());
        }
        if (hasKey && privateKey.length() > MAX_PRIVATE_KEY_CHARS) {
            throw new IllegalArgumentException("a repository private key is at most " + MAX_PRIVATE_KEY_CHARS
                    + " characters, got " + privateKey.length());
        }
    }

    @Override
    public String toString() {
        return "GitCredentials[redacted, username=" + username + "]";
    }
}
