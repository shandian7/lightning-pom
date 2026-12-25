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
package com.lightningpom.agent.file;

import com.lightningpom.protocol.ServiceDefinitionPayload;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The agent's durable last word on service definitions. The cache exists so the agent can keep an
 * {@code autoStart} service alive across its own restart while the control plane is unreachable; a deleted
 * definition is represented by a tombstone, so a stale frame cannot resurrect it.
 *
 * <p>The file contains the same material the definition frame carried, including environment values, because
 * an offline relaunch needs them. That is a deliberate, documented trade: the agent already holds those values
 * in the running process's environment, and the file is created 0600 under a 0700 directory. The cache is not a
 * second secret store and is never uploaded anywhere.
 *
 * <p>A missing or unreadable file is an empty cache, not a startup failure. Failing closed here means "start
 * nothing until the control plane says so", which is the same rule a first boot follows.
 */
public final class ServiceStateStore {

    private static final String FILE_NAME = "definitions.json";

    private static final System.Logger LOG = System.getLogger(ServiceStateStore.class.getName());

    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private final Path root;
    private final Path file;

    public ServiceStateStore(Path root) {
        this.root = root;
        this.file = root == null ? null : root.resolve(FILE_NAME);
    }

    public static ServiceStateStore disabled() {
        return new ServiceStateStore(null);
    }

    public boolean enabled() {
        return file != null;
    }

    /** One consistent read of both halves. A cache file that cannot be parsed yields the empty state. */
    public State load() {
        if (file == null || !Files.isRegularFile(file)) {
            return State.empty();
        }
        try {
            Stored stored = JSON.readValue(Files.readString(file, StandardCharsets.UTF_8), Stored.class);
            List<ServiceDefinitionPayload> definitions =
                    stored.definitions() == null ? List.of() : List.copyOf(stored.definitions());
            Map<String, Long> tombstones = stored.tombstones() == null ? Map.of() : Map.copyOf(stored.tombstones());
            return new State(definitions, tombstones);
        } catch (IOException | RuntimeException unreadable) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "the service definition cache is unreadable and is ignored: " + unreadable.getMessage());
            return State.empty();
        }
    }

    /** Replaces the cache. The write is atomic, so a crash leaves either the old file or the new one. */
    public void save(State state) {
        if (file == null) {
            return;
        }
        try {
            Files.createDirectories(root);
            restrict(root, true);
            Path temp = Files.createTempFile(root, "definitions", ".tmp");
            Files.writeString(
                    temp,
                    JSON.writeValueAsString(
                            new Stored(List.copyOf(state.definitions()), Map.copyOf(state.tombstones()))),
                    StandardCharsets.UTF_8);
            restrict(temp, false);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException _) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            restrict(file, false);
        } catch (IOException | RuntimeException failure) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "the service definition cache could not be written: " + failure.getMessage());
        }
    }

    /** POSIX permissions where the filesystem has them; Windows and exotic mounts simply skip this. */
    private static void restrict(Path path, boolean directory) {
        try {
            Set<PosixFilePermission> permissions = directory
                    ? Set.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE)
                    : Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
            Files.setPosixFilePermissions(path, permissions);
        } catch (UnsupportedOperationException | IOException bestEffortFailure) {
            // A filesystem without POSIX permissions cannot express the 0600 rule; the location is still private.

            System.getLogger(ServiceStateStore.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    private record Stored(List<ServiceDefinitionPayload> definitions, Map<String, Long> tombstones) {}

    /** The definitions to restore and the ids the control plane already deleted, with the delete's version. */
    public record State(List<ServiceDefinitionPayload> definitions, Map<String, Long> tombstones) {

        public State {
            definitions = definitions == null ? List.of() : List.copyOf(definitions);
            tombstones = tombstones == null ? Map.of() : new LinkedHashMap<>(tombstones);
        }

        public static State empty() {
            return new State(List.of(), Map.of());
        }
    }
}
