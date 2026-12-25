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
 * One file a release can collect from a successful run: the name it has in the runner's artifact root,
 * whether it is the packed form of a directory, and how many bytes it holds.
 *
 * <p>The manifest is a text file rather than a frame: a release happens long after the build session ended,
 * so the facts it needs must survive on the machine, and the artifact root is where they already live.
 *
 * <p>The size is there because a release has to know how much room its rollback backups will take before it
 * starts moving bytes. It is not an optimisation: the control plane refuses a release whose
 * backups would not fit, and it cannot compute that without knowing what it is about to ship. A manifest
 * written before the size was part of the format carries {@link #UNKNOWN_SIZE} instead, and a release that
 * reads one falls back to measuring the backups as it takes them.
 */
public record BuildArtifact(String name, boolean directory, long sizeBytes) {

    /** A name is one path segment: letters, digits, dots, dashes and underscores. */
    public static final String NAME_SHAPE = "[A-Za-z0-9][A-Za-z0-9._-]*";

    /**
     * The size a manifest that predates the size column carries.
     *
     * <p>Negative rather than zero, because zero is a size a file really can have and a manifest that said
     * zero would be read as an empty artifact rather than as an answer nobody wrote down.
     */
    public static final long UNKNOWN_SIZE = -1L;

    public BuildArtifact {
        if (name == null || name.isEmpty() || !name.matches(NAME_SHAPE)) {
            throw new IllegalArgumentException("an artifact name is one plain path segment, got '" + name + "'");
        }
        if (sizeBytes < UNKNOWN_SIZE) {
            throw new IllegalArgumentException("an artifact size cannot be negative, got " + sizeBytes);
        }
    }

    /** Whether this artifact's size is known; a manifest of the old format cannot say. */
    public boolean sizeKnown() {
        return sizeBytes != UNKNOWN_SIZE;
    }
}
