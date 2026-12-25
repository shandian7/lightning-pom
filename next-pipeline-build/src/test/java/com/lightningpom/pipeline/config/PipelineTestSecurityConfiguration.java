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
package com.lightningpom.pipeline.config;

import com.lightningpom.core.security.PasswordHasher;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The one bean these suites need that a web slice of this service has no business owning: a password hasher for
 * seeding member rows.
 *
 * <p>Signing in is identity's route and these suites do not call it; they state the caller directly and seed the
 * account rows the rules read. A fixed, clearly-non-production digest keeps that seeding honest without pretending
 * to test Argon2 - the real hasher's cost and format belong to identity's own suite.
 */
@Configuration(proxyBeanMethods = false)
public class PipelineTestSecurityConfiguration {

    @Bean
    PasswordHasher testPasswordHasher() {
        return new FixedPasswordHasher();
    }

    /** The prefix marks every encoded value as this fixture's, so none can be mistaken for a stored verifier. */
    private static final class FixedPasswordHasher implements PasswordHasher {

        @Override
        public String hash(char[] password) {
            return "test:" + digest(password);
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
