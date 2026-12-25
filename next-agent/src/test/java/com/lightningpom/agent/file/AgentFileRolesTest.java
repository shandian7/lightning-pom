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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The serve-only role the build runner plays: its artifact root is readable over the pull frames, and the
 * same session never accepts a push.
 *
 * <p>The distinction is not cosmetic. The runner's data directory also holds build workspaces and its
 * identity; a role that advertised a write into any of it would be a file manager nobody configured.
 */
class AgentFileRolesTest {

    @Test
    void aServingRoleAdvertisesFilesAndRefusesPush(@TempDir Path dir) {
        FileRoots roots = FileRoots.parse("artifacts=" + dir.toAbsolutePath(), FileRoots.DEFAULT_MAX_FILE_BYTES);

        AgentFileRoles roles = AgentFileRoles.serving(roots, dir);

        assertTrue(roles.advertisesFiles(), "the control plane only pulls when HELLO says files");
        assertTrue(roles.serves().canServeFiles());
        assertFalse(roles.receives().canAcceptFiles(), "a runner's artifact root is read-only over this session");
    }
}
