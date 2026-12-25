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
import com.lightningpom.core.port.FilePullGateway;
import java.util.Objects;

/**
 * The receiving half of {@link MeteredFilePushGateway}: a pull's driver holds the same in-flight gauge while
 * it assembles the spool, and its outcome is counted in the same {@code finally}.
 */
public final class MeteredFilePullGateway implements FilePullGateway {

    private final FilePullGateway delegate;
    private final ControlPlaneMetrics metrics;

    public MeteredFilePullGateway(FilePullGateway delegate, ControlPlaneMetrics metrics) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
    }

    @Override
    public Pulled pull(AgentRecord agent, FilePull pull) {
        metrics.transferStarted(ControlPlaneMetrics.TransferDirection.PULL);
        boolean completed = false;
        try {
            Pulled pulled = delegate.pull(agent, pull);
            completed = true;
            return pulled;
        } finally {
            metrics.transferFinished(ControlPlaneMetrics.TransferDirection.PULL, completed);
        }
    }
}
