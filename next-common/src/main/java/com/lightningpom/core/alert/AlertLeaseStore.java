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
package com.lightningpom.core.alert;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;

/**
 * The per-tenant evaluator lease. One instance at a time evaluates a tenant; a dead instance's lease expires
 * and the next scan takes it over.
 */
public interface AlertLeaseStore {

    /** Tenants with enabled rules whose lease is absent or expired, least recently evaluated first. */
    List<TenantId> due(Instant now, int limit);

    boolean claim(TenantId tenant, String owner, Instant now, Instant until);

    /** Releases the claim and records when this tenant was last evaluated. */
    void finish(TenantId tenant, String owner, Instant now);
}
