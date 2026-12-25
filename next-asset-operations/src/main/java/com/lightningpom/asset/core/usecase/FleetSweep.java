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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantRecord;
import com.lightningpom.core.identity.TenantStore;
import java.util.stream.Stream;

/** The tenant sweep behind the platform administrator's fleet reads. */
final class FleetSweep {

    private FleetSweep() {}

    /**
     * Every tenant whose rows can exist. The standalone bootstrap owns agents, upgrades and an audit chain
     * without ever having a row in the tenant table - a status query on it answers active by definition -
     * so the roster alone would answer an empty fleet for the one deployment shape that has exactly one
     * tenant. The id is a constant, so the sweep cannot collide with a minted tenant.
     */
    static Stream<TenantId> sweep(TenantStore tenants) {
        return Stream.concat(
                        Stream.of(TenantId.STANDALONE),
                        tenants.listAll().stream().map(TenantRecord::id))
                .distinct();
    }
}
