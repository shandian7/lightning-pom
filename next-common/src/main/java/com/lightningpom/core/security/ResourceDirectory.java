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
package com.lightningpom.core.security;

import com.lightningpom.core.TenantId;
import java.util.Set;
import java.util.UUID;

/**
 * Proves that CUSTOM scope ids name rows this tenant can actually reach.
 *
 * <p>Only resource types with a stable tenant-scoped id are asked; history and ephemeral rows deliberately do
 * not implement this port, because "the row is gone" is not the same as "the id is foreign".
 */
public interface ResourceDirectory {

    /** The subset of {@code ids} with no row for this tenant; empty means all were found. */
    Set<UUID> missing(TenantId tenant, ResourceType type, Set<UUID> ids);
}
