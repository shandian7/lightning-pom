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
package com.lightningpom.protocol;

import java.util.List;

/**
 * Periodic liveness report. {@code runningCommands} lets the control plane reconcile commands whose
 * result frame was lost without assuming the outcome. {@code completedTransfers} lets it reconcile pushes
 * the agent has published but whose terminal frame never reached a living driver: the row still claims
 * {@code IN_FLIGHT} while the file is already whole on the machine.
 * Both lists default to empty so a peer that predates a field reports nothing rather than failing the frame.
 */
public record Heartbeat(
        long uptimeMillis,
        ProtocolVersion agentProtocolVersion,
        List<String> runningCommands,
        List<String> completedTransfers) {

    public Heartbeat {
        runningCommands = runningCommands == null ? List.of() : List.copyOf(runningCommands);
        completedTransfers = completedTransfers == null ? List.of() : List.copyOf(completedTransfers);
    }
}
