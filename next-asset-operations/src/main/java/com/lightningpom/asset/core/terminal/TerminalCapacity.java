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
package com.lightningpom.asset.core.terminal;

import com.lightningpom.core.TenantId;

/**
 * Whether another terminal may be opened, answered per instance in this delivery. It is a port so the ticket
 * use case can refuse before minting a ticket; the WebSocket handler owns the acquire/release pair.
 */
public interface TerminalCapacity {

    boolean hasRoom(TenantId tenant, String userId);
}
