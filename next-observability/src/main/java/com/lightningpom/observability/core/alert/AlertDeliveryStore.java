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
package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Pending, sent and dead deliveries. The evaluator's lease holder is the only writer. */
public interface AlertDeliveryStore {

    void create(AlertDelivery delivery);

    List<AlertDelivery> due(TenantId tenant, Instant now, int limit);

    Optional<AlertDelivery> find(TenantId tenant, UUID id);

    void update(AlertDelivery delivery);

    /** Requeues a dead delivery only while it is still dead; a concurrent send wins and this returns false. */
    default boolean resend(AlertDelivery delivery) {
        update(delivery);
        return true;
    }

    PageResult<AlertDelivery> page(TenantId tenant, PageRequest request);

    /** Delivery counts per status, in one tenant-scoped aggregate row. */
    Summary summary(TenantId tenant);

    /** Zero-filled buckets, so an empty queue and an unread queue cannot look the same. */
    record Summary(int total, int pending, int sent, int dead) {}
}
