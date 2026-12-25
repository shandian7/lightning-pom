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
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.util.Optional;
import java.util.UUID;

/** The tenant-scoped channel rows. Names are unique per tenant; a changed config replaces the whole row. */
public interface AlertChannelStore {

    /** @param query a name fragment to match, or null for the unfiltered page */
    PageResult<AlertChannel> page(TenantId tenant, String query, PageRequest request);

    Optional<AlertChannel> find(TenantId tenant, UUID id);

    void create(AlertChannel channel);

    void update(AlertChannel channel);

    boolean delete(TenantId tenant, UUID id);
}
