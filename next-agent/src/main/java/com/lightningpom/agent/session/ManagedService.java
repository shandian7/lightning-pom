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
package com.lightningpom.agent.session;

import com.lightningpom.agent.file.ServiceLogStore;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceHealth;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ScheduledFuture;

/** One cached service's mutable runtime state, guarded by its own monitor where the field is written. */
final class ManagedService {

    final ServiceDefinitionPayload definition;
    Process process;
    volatile ServiceLogStore.Sink sink;
    ServiceActualState actual = ServiceActualState.STOPPED;
    ServiceDesiredState desired = ServiceDesiredState.STOPPED;
    Integer exitCode;
    String lastError;
    ServiceHealth health = ServiceHealth.UNKNOWN;
    int probeFailures;
    String probeError;
    long nextProbeAt;
    int restartCount;
    int backoffIndex;
    final Deque<Long> crashes = new ArrayDeque<>();
    ScheduledFuture<?> pendingRestart;

    ManagedService(ServiceDefinitionPayload definition) {
        this.definition = definition;
    }

    Long pid() {
        return process == null ? null : process.pid();
    }
}
