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
package com.lightningpom.asset.core.command;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.util.UUID;

/**
 * A linked target whose run is still QUEUED past the stale window: the executor died before it could mark the
 * run running, so the command never ran. Carries the tenant (from the batch) so the dispatcher can close the
 * run row without a second lookup.
 */
public record CommandBatchStaleRun(TenantId tenant, UUID batchId, AgentId agent, UUID runId) {}
