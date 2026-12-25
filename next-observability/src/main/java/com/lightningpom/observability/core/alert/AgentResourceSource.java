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
package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.UUID;

/** The latest host sample per agent, or none when that agent has never reported. */
@FunctionalInterface
public interface AgentResourceSource {
    List<AlertSnapshot.AgentResource> samples(TenantId tenant, List<UUID> agentIds);

    static AgentResourceSource none() {
        return (tenant, agentIds) -> List.of();
    }
}
