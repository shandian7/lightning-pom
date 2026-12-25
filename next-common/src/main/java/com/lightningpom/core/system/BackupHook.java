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
package com.lightningpom.core.system;

import java.util.Optional;

/**
 * The backup an upgrade must be able to fall back to (upgrade centre P4).
 *
 * <p>Why this is a port and not a dump the platform writes itself: what a restore needs is a deployment fact.
 * A single-node delivery holds one SQLite file that can be copied; a cluster holds a MySQL server that needs a
 * logical dump taken with the right transaction and the right options, and a plausible-looking export written
 * by hand is worse than no backup at all, because it is trusted. The command that does it correctly belongs to
 * the deployment, exactly like the restart command beside this port.
 *
 * <p>An unconfigured hook answers empty rather than pretending, and the executor refuses to swap the pointer
 * for an empty answer unless the deployment has explicitly accepted that risk - a release that cannot be
 * rolled back past the swap is not an upgrade anyone agreed to.
 */
public interface BackupHook {

    /**
     * Takes the pre-upgrade backup.
     *
     * @param reason what the backup is for, in the operator's words
     * @return a short description of the artifact written (a path, a dump name), or empty when this deployment
     *     has no backup step at all
     * @throws IllegalStateException when the step was configured and failed - a backup nobody verified is not
     *     a backup, and the executor treats it as a failed upgrade rather than carrying on
     */
    Optional<String> backup(String reason);
}
