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
package com.lightningpom.arch;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The repository root and a file read, shared by the inventory tests.
 *
 * <p>Five registries needed the same two lines, and the clone ratchet counted them as one duplication - which is
 * the ratchet doing its job: boilerplate repeated per file is still boilerplate. A full gate runs from the root,
 * an isolated run from this module, and both must find the same tree.
 */
final class RepoTree {

    private RepoTree() {}

    static Path root() {
        Path here = Path.of(System.getProperty("user.dir"));
        if (Files.isDirectory(here.resolve("next-archtests"))) {
            return here;
        }
        Path parent = here.getParent();
        if (parent != null && Files.isDirectory(parent.resolve("next-archtests"))) {
            return parent;
        }
        return here;
    }

    static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
    }
}
