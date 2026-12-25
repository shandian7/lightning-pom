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
 * Frame 77: the control plane's complete list of definition ids for one agent, sent after a reconcile.
 *
 * <p>The frame exists because a definition deleted while the agent was offline leaves no definition frame to
 * deliver: the row is gone, so the next connect can only say what still exists. The agent deletes every cached
 * service not named here and keeps a tombstone for each, which is the only way a durable cache cannot resurrect
 * a service the operator already removed.
 */
public record ServiceSnapshotFrame(List<String> serviceIds) {

    public static final int MAX_SERVICES = 1_000;

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    public ServiceSnapshotFrame {
        serviceIds = serviceIds == null ? List.of() : List.copyOf(serviceIds);
        if (serviceIds.size() > MAX_SERVICES) {
            throw new IllegalArgumentException("a snapshot names at most " + MAX_SERVICES + " services");
        }
        for (String id : serviceIds) {
            if (id == null || !id.matches(UUID_SHAPE)) {
                throw new IllegalArgumentException("a snapshot service id must be a UUID");
            }
        }
    }
}
