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

/**
 * How the executor asks the installation to restart itself (upgrade centre P2).
 *
 * <p>The executor deliberately does not know whether this deployment runs under systemd, WinSW or a bare
 * {@code start.sh}: those are deployment facts, and guessing one would make the executor wrong everywhere
 * else. It asks through this port and the deployment supplies the answer.
 */
public interface RestartHook {

    /**
     * Restarts the control plane.
     *
     * @return whether the restart was actually requested - a hook that only records must say so, because the
     *     executor reports "restarted" only when something will really come back up
     */
    boolean restart(String reason);
}
