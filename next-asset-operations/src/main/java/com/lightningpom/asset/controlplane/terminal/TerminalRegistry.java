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
package com.lightningpom.asset.controlplane.terminal;

import com.lightningpom.asset.core.terminal.TerminalCapacity;
import com.lightningpom.core.TenantId;
import java.util.HashMap;
import java.util.Map;

/**
 * Per-instance terminal counts. Limits are per process on purpose: a cluster-wide count would need a shared
 * table and a heartbeat to age it out, and the design says so rather than pretending the number is fleet-wide.
 */
public final class TerminalRegistry implements TerminalCapacity {

    private final int maxPerUser;
    private final int maxPerTenant;
    private final Map<String, Integer> perUser = new HashMap<>();
    private final Map<TenantId, Integer> perTenant = new HashMap<>();

    public TerminalRegistry(int maxPerUser, int maxPerTenant) {
        if (maxPerUser < 1 || maxPerTenant < 1) {
            throw new IllegalArgumentException("terminal limits must be at least 1");
        }
        this.maxPerUser = maxPerUser;
        this.maxPerTenant = maxPerTenant;
    }

    @Override
    public synchronized boolean hasRoom(TenantId tenant, String userId) {
        return perUser.getOrDefault(key(tenant, userId), 0) < maxPerUser
                && perTenant.getOrDefault(tenant, 0) < maxPerTenant;
    }

    public synchronized boolean acquire(TenantId tenant, String userId) {
        if (!hasRoom(tenant, userId)) {
            return false;
        }
        perUser.merge(key(tenant, userId), 1, Integer::sum);
        perTenant.merge(tenant, 1, Integer::sum);
        return true;
    }

    public synchronized void release(TenantId tenant, String userId) {
        perUser.computeIfPresent(key(tenant, userId), (ignored, count) -> count <= 1 ? null : count - 1);
        perTenant.computeIfPresent(tenant, (ignored, count) -> count <= 1 ? null : count - 1);
    }

    private static String key(TenantId tenant, String userId) {
        return tenant + "/" + userId;
    }
}
