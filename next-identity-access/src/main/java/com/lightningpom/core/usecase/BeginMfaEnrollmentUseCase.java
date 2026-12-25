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
package com.lightningpom.core.usecase;

import com.lightningpom.core.identity.MfaAlreadyEnrolledException;
import com.lightningpom.core.identity.MfaEnrollmentSupersededException;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.Base32;
import com.lightningpom.core.security.MfaSecretCipher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Totp;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Generates a secret and stores it sealed, but does not call the account enrolled.
 *
 * <p>The gap is the point: until the person proves they can produce a code, the secret may be sitting in a QR
 * code that was never scanned, and treating that as a second factor would be trusting an intention.
 */
public final class BeginMfaEnrollmentUseCase {

    public static final String ISSUER = "LightningPom";

    private final MfaStore store;
    private final MfaSecretCipher cipher;
    private final UserStore users;

    public BeginMfaEnrollmentUseCase(MfaStore store, MfaSecretCipher cipher, UserStore users) {
        this.store = Objects.requireNonNull(store, "store");
        this.cipher = Objects.requireNonNull(cipher, "cipher");
        this.users = Objects.requireNonNull(users, "users");
    }

    public Enrollment begin(Principal caller, Instant now) {
        UUID userId = caller.userId();
        byte[] secret = Totp.newSecret();
        String sealed = cipher.encrypt(userId, secret);
        for (int attempt = 0; attempt < 3; attempt++) {
            Optional<MfaStore.MfaRecord> current = store.find(userId);
            if (current.filter(MfaStore.MfaRecord::confirmed).isPresent()) {
                throw new MfaAlreadyEnrolledException();
            }
            Optional<String> expected = current.map(MfaStore.MfaRecord::secretCiphertext);
            if (store.savePending(userId, sealed, expected, now)) {
                String encoded = Base32.encode(secret);
                return new Enrollment(encoded, provisioningUri(caller, encoded));
            }
        }
        throw new MfaEnrollmentSupersededException();
    }

    /**
     * The label is the login name, not the account id: an authenticator list is read by a person, and the id is
     * a value they have never had to remember. The issuer is repeated in both the label and the query parameter
     * because different apps read different ones.
     */
    private String provisioningUri(Principal caller, String secret) {
        String loginName =
                users.findById(caller.userId()).map(UserAccount::loginName).orElse(caller.id());
        return "otpauth://totp/" + encode(ISSUER + ":" + loginName) + "?secret=" + secret + "&issuer=" + encode(ISSUER)
                + "&algorithm=SHA1&digits=" + Totp.DIGITS + "&period=" + Totp.PERIOD_SECONDS;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    public record Enrollment(String secret, String otpauthUri) {}
}
