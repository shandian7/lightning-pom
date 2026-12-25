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
package com.lightningpom.identity.controlplane.security;

import com.lightningpom.core.security.PasswordHasher;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

/**
 * Argon2id at the OWASP minimum for interactive logins: 19 MiB, 2 iterations, parallelism 1. The
 * encoded form is self-describing, so a parameter change later can still verify stored hashes.
 *
 * <p>Passwords never become a {@code String} here: {@code char[]} is encoded straight into a byte
 * array that is wiped as soon as derivation is done. Spring's own encoder takes a
 * {@code CharSequence}, which would have put an immutable copy of every password on the heap for the
 * life of the process.
 */
public final class Argon2PasswordHasher implements PasswordHasher {

    private static final System.Logger LOG = System.getLogger(Argon2PasswordHasher.class.getName());

    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;
    private static final int MEMORY_KIB = 19_456;
    private static final int ITERATIONS = 2;
    private static final int PARALLELISM = 1;

    /**
     * Fixed salt so {@link #burn(char[])} costs the same as a real verification without ever being
     * compared against anything.
     */
    private static final byte[] BURN_SALT = "lightningpom-burn".getBytes(StandardCharsets.UTF_8);

    private static final Base64.Encoder B64 = Base64.getEncoder().withoutPadding();
    private static final Base64.Decoder B64_DEC = Base64.getDecoder();
    private static final SecureRandom RANDOM = new SecureRandom();

    @Override
    public String hash(char[] password) {
        byte[] secret = toBytes(password);
        try {
            byte[] salt = new byte[SALT_BYTES];
            RANDOM.nextBytes(salt);
            byte[] digest = derive(secret, salt, MEMORY_KIB, ITERATIONS, PARALLELISM);
            return header(MEMORY_KIB, ITERATIONS, PARALLELISM) + B64.encodeToString(salt) + "$"
                    + B64.encodeToString(digest);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }

    @Override
    public boolean matches(char[] password, String encoded) {
        if (password == null || encoded == null) {
            return false;
        }
        Params params = parse(encoded);
        if (params == null) {
            return false;
        }

        byte[] secret = toBytes(password);
        try {
            byte[] candidate = derive(secret, params.salt, params.memoryKib, params.iterations, params.parallelism);
            return MessageDigest.isEqual(candidate, params.digest);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }

    @Override
    public void burn(char[] password) {
        byte[] secret = toBytes(password == null ? new char[0] : password);
        try {
            derive(secret, BURN_SALT, MEMORY_KIB, ITERATIONS, PARALLELISM);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }

    private static String header(int memoryKib, int iterations, int parallelism) {
        return "$argon2id$v=19$m=" + memoryKib + ",t=" + iterations + ",p=" + parallelism + "$";
    }

    private static byte[] derive(byte[] secret, byte[] salt, int memoryKib, int iterations, int parallelism) {
        Argon2Parameters parameters = new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt)
                .withMemoryAsKB(memoryKib)
                .withIterations(iterations)
                .withParallelism(parallelism)
                .build();

        Argon2BytesGenerator generator = new Argon2BytesGenerator();
        generator.init(parameters);
        byte[] out = new byte[HASH_BYTES];
        generator.generateBytes(secret, out);
        return out;
    }

    private static byte[] toBytes(char[] password) {
        ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password));
        byte[] out = new byte[encoded.remaining()];
        encoded.get(out);
        return out;
    }

    private static Params parse(String encoded) {
        try {
            if (!encoded.startsWith("$argon2id$v=19$")) {
                return null;
            }
            String[] parts = encoded.split("\\$", 6);
            if (parts.length != 6) {
                return null;
            }
            String[] options = parts[3].split(",");
            if (options.length != 3) {
                return null;
            }
            return new Params(
                    Integer.parseInt(options[0].substring(2)),
                    Integer.parseInt(options[1].substring(2)),
                    Integer.parseInt(options[2].substring(2)),
                    B64_DEC.decode(parts[4]),
                    B64_DEC.decode(parts[5]));
        } catch (RuntimeException e) {
            // A stored hash that no longer parses is a data anomaly, not a wrong password - saying so
            // keeps the two apart on a screen that only ever shows "sign-in failed".
            LOG.log(System.Logger.Level.WARNING, "a stored password hash is malformed; treating it as a non-match", e);
            return null;
        }
    }

    private record Params(int memoryKib, int iterations, int parallelism, byte[] salt, byte[] digest) {}
}
