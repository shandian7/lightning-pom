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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;

/**
 * The lookup every Docker read shares. Kept out of the use cases so all four refuse an unknown or revoked
 * machine with the same words, and so none of them has to be the one the other three import from.
 */
final class DockerReadScope {

    private DockerReadScope() {}

    static AgentRecord resolve(AgentStore agents, TenantId tenant, AgentId agent) {
        return AgentScope.requireActive(agents, tenant, agent);
    }
}
