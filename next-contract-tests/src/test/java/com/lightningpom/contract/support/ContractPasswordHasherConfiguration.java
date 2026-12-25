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
package com.lightningpom.contract.support;

import com.lightningpom.core.security.PasswordHasher;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * A deterministic password hasher for single-service web slices that seed member rows without owning identity's
 * Argon2 configuration. Sign-in belongs to identity-access; these slices state the caller directly and only need a
 * verifier whose hash and match agree on the seeded secrets. The real hasher is covered by identity's own suite.
 */
@Configuration(proxyBeanMethods = false)
public class ContractPasswordHasherConfiguration {

    @Bean
    PasswordHasher contractTestPasswordHasher() {
        return new FixedPasswordHasher();
    }

    private static final class FixedPasswordHasher implements PasswordHasher {

        @Override
        public String hash(char[] password) {
            return "contract-test:" + digest(password);
        }

        @Override
        public boolean matches(char[] password, String encoded) {
            return password != null && encoded != null && encoded.equals(hash(password));
        }

        @Override
        public void burn(char[] password) {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
        }

        private static String digest(char[] password) {
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                for (char c : password) {
                    digest.update((byte) (c >> 8));
                    digest.update((byte) c);
                }
                return HexFormat.of().formatHex(digest.digest());
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }
}
