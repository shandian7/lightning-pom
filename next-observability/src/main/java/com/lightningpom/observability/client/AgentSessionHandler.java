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
package com.lightningpom.observability.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.observability.core.alert.AlertSnapshot.AgentResource;
import java.util.List;
import java.util.UUID;

/**
 * The agent session broker, as the observability service sees it.
 *
 * <p>The sessions live in the access-gateway service; the observability service only asks for the latest
 * host sample per agent, and only for the agents an alert is about.
 */
public interface AgentSessionHandler {

    /** The latest host sample of each named agent; an agent that never reported is simply absent. */
    List<AgentResource> agentResources(TenantId tenant, List<UUID> agentIds);
}
