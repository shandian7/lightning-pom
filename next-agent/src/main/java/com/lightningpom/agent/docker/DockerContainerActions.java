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
package com.lightningpom.agent.docker;

import com.lightningpom.protocol.DockerContainerAction;
import java.util.Locale;

/** One container action, translated into the engine command that carries it out. */
final class DockerContainerActions {

    private DockerContainerActions() {}

    static void perform(DockerClientPool clients, DockerContainerAction action, String containerId, boolean force) {
        DockerGuard.acting(action.name().toLowerCase(Locale.ROOT) + " " + containerId, () -> {
            switch (action) {
                case START -> clients.listing().startContainerCmd(containerId).exec();
                case STOP -> clients.listing().stopContainerCmd(containerId).exec();
                case RESTART ->
                    clients.listing().restartContainerCmd(containerId).exec();
                case PAUSE -> clients.listing().pauseContainerCmd(containerId).exec();
                case UNPAUSE ->
                    clients.listing().unpauseContainerCmd(containerId).exec();
                case REMOVE ->
                    clients.listing()
                            .removeContainerCmd(containerId)
                            .withForce(force)
                            .exec();
            }
        });
    }
}
