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
package com.lightningpom.pipeline.client;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.FilePullGateway.FilePull;
import com.lightningpom.core.port.FilePullGateway.Pulled;
import com.lightningpom.core.security.Principal;
import java.time.Instant;

/**
 * Taking one file off one machine.
 *
 * <p>The file channel belongs to the asset-operations service. A release reads the runner's artifact tree
 * through it, and the two entries are two different doors: {@code pull} addresses a managed machine, while
 * {@code pullFromRunner} addresses a runner row - which is not dispatchable and must not be asked for
 * anything but its read-only artifact tree.
 */
public interface PullFileUseCase {

    /** Pulls one file off a managed machine. */
    Pulled pull(Principal caller, TenantId tenant, AgentId id, FilePull pull, Instant now);

    /** Pulls one file off a runner's read-only artifact tree. */
    Pulled pullFromRunner(Principal caller, TenantId tenant, AgentId id, FilePull pull, Instant now);
}
