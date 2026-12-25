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
package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.protocol.NodeMetrics;

/**
 * Where an agent's metric samples are kept.
 *
 * <p>The history itself belongs to the observability service: the raw samples and their five-minute rollups
 * are its rows, and a gateway may not write them. The gateway is the one that sees the samples arrive on the
 * socket, so this is the door it would use to hand them over.
 *
 * <p>A deployment with no observability service beside it uses {@link #disabled()}: the samples are simply
 * not kept, and the live session still reports its latest value.
 */
public interface MetricSampleSink {

    /** Appends one sample and folds it into the five-minute rollup. */
    void appendSample(TenantId tenant, AgentId agent, NodeMetrics sample);

    /** The shape a deployment without a metric history uses: the samples are simply not kept. */
    static MetricSampleSink disabled() {
        return (tenant, agent, sample) -> {};
    }
}
