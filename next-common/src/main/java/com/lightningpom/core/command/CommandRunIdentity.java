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
package com.lightningpom.core.command;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.util.UUID;

/** Which command run this is: id, tenant, agent, actor, command id and optional script. */
public record CommandRunIdentity(
        UUID id, TenantId tenant, AgentId agent, String actor, String commandId, UUID scriptId) {}
