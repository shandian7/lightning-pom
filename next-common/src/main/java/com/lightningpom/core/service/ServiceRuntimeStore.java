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
package com.lightningpom.core.service;

import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The runtime mirror rows. An upsert is keyed by (tenant, service); a report replaces the whole mirror row. */
public interface ServiceRuntimeStore {

    Optional<ServiceRuntime> find(TenantId tenant, UUID serviceId);

    /** The whole tenant's mirror, used by the bounded SERVICE_FAILED alert scan. */
    List<ServiceRuntime> list(TenantId tenant);

    void upsert(ServiceRuntime runtime);

    boolean delete(TenantId tenant, UUID serviceId);
}
