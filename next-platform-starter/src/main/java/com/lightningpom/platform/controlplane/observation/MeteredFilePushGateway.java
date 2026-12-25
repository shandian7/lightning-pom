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
package com.lightningpom.platform.controlplane.observation;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.FilePushGateway;
import java.util.Objects;

/**
 * Counts the push calls a driver is holding, so "three transfers in flight" is a number a monitor can read
 * instead of a guess from the ledger's last write.
 *
 * <p>The counter moves in a {@code finally}: an {@link com.lightningpom.core.port.AgentUnreachableException} or a
 * refusal thrown out of the delegate decrements the gauge just like a published file does, and only the
 * acknowledged return increments {@code lightningpom.transfer.completed}. The failure itself keeps its own type and
 * reaches the caller untouched.
 */
public final class MeteredFilePushGateway implements FilePushGateway {

    private final FilePushGateway delegate;
    private final ControlPlaneMetrics metrics;

    public MeteredFilePushGateway(FilePushGateway delegate, ControlPlaneMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
    }

    @Override
    public Pushed push(AgentRecord agent, FilePush push) {
        metrics.transferStarted(ControlPlaneMetrics.TransferDirection.PUSH);
        boolean completed = false;
        try {
            Pushed pushed = delegate.push(agent, push);
            completed = true;
            return pushed;
        } finally {
            metrics.transferFinished(ControlPlaneMetrics.TransferDirection.PUSH, completed);
        }
    }
}
