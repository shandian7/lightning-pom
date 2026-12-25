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
package com.lightningpom.core.port;

import com.lightningpom.core.TenantId;

/** Ends the live command sockets of every agent in a tenant. Deliveries with an agent transport implement it;
 *  the control plane adapters are the only caller-facing answer, used when a tenant is suspended. */
@FunctionalInterface
public interface AgentSessionCloser {

    /** Closes each active (and pending) agent session standing in {@code tenant}, with the given reason. */
    void closeTenant(TenantId tenant, String reason);
}
