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
package com.lightningpom.platform.controlplane.crypto;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Finds the deployment's credential key, shared by every service that seals or rotates sealed rows.
 *
 * <p>The cluster profile refuses to start without one: two instances that cannot open the same rows
 * would answer differently about the same credential, and a deployment that let that happen would
 * discover it on the first use. Standalone is allowed to generate a local key file once, because a
 * fresh single-machine install has no other place to keep it; the file is written owner-read/write
 * only and the log says where it is, since losing it is losing every stored credential.
 */
public final class CredentialKeyResolver {

    public static final String KEY_PROPERTY = "lightningpom.asset.credential-key";
    public static final String FILE_PROPERTY = "lightningpom.asset.credential-key-file";
    public static final String DEFAULT_FILE = "asset-credential.key";

    private static final int KEY_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Logger log = LoggerFactory.getLogger(CredentialKeyResolver.class);

    private CredentialKeyResolver() {}

    public static byte[] resolve(Environment environment, String configured, String file, String datasourceUrl) {
        if (configured != null && !configured.isBlank()) {
            return decode(configured, "property " + KEY_PROPERTY);
        }
        if (environment.acceptsProfiles(Profiles.of("cluster"))) {
            throw new IllegalStateException(KEY_PROPERTY + " is required while the cluster profile is active:"
                    + " every instance has to open the same stored credentials");
        }
        Path path = file != null && !file.isBlank() ? Path.of(file) : defaultFile(datasourceUrl);
        try {
            if (Files.isRegularFile(path)) {
                return decode(Files.readString(path, StandardCharsets.UTF_8).trim(), path.toString());
            }
            byte[] key = new byte[KEY_BYTES];
            RANDOM.nextBytes(key);
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            writeNew(path, key);
            log.warn(
                    "Generated a new credential key at {}. Back it up with the database: stored"
                            + " credentials cannot be opened without it.",
                    path.toAbsolutePath());
            return key;
        } catch (FileAlreadyExistsException _) {
            return readExisting(path);
        } catch (IOException e) {
            throw new IllegalStateException("cannot read or create the credential key at " + path, e);
        }
    }

    /**
     * The default file sits beside the SQLite database, not in the process's working directory: a
     * standalone deployment's data and the key that opens it belong to the same backup, and a test
     * that points the datasource at {@code target/} gets its key under {@code target/} as well.
     */
    private static Path defaultFile(String datasourceUrl) {
        String prefix = "jdbc:sqlite:";
        if (datasourceUrl != null && datasourceUrl.startsWith(prefix)) {
            String location = datasourceUrl.substring(prefix.length());
            int slash = location.lastIndexOf('/');
            if (slash > 0) {
                return Path.of(location.substring(0, slash)).resolve(DEFAULT_FILE);
            }
        }
        return Path.of(DEFAULT_FILE);
    }

    private static byte[] readExisting(Path path) {
        try {
            return decode(Files.readString(path, StandardCharsets.UTF_8).trim(), path.toString());
        } catch (IOException e) {
            throw new IllegalStateException("cannot read the credential key at " + path, e);
        }
    }

    private static void writeNew(Path path, byte[] key) throws IOException {
        Files.writeString(
                path,
                Base64.getEncoder().encodeToString(key),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE);
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException _) {
            log.warn("This filesystem cannot express owner-only permissions; keep {} out of shared paths.", path);
        }
    }

    private static byte[] decode(String value, String where) {
        try {
            byte[] key = Base64.getDecoder().decode(value.trim());
            if (key.length != KEY_BYTES) {
                throw new IllegalStateException(where + " must decode to " + KEY_BYTES + " bytes, got " + key.length);
            }
            return key;
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(where + " is not a base64 value", e);
        }
    }
}
