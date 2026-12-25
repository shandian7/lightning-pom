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
package com.lightningpom.core.variable;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.util.List;
import java.util.Optional;

/**
 * The tenant-wide variable set.
 *
 * <p>{@link #listAll} exists beside {@link #page} because the run path needs every value at once, while the
 * console needs one page and no values at all. Keeping them apart is what stops the run path from paginating
 * (a missing page would silently run with a subset) and stops the console from reading secrets it must not show.
 */
public interface TenantVariableStore {

    PageResult<TenantVariable> page(TenantId tenant, PageRequest request);

    /** Every row, for the merge a run performs. Ordered by name so two runs render identically. */
    List<TenantVariable> listAll(TenantId tenant);

    Optional<TenantVariable> find(TenantId tenant, String key);

    /** Inserts or replaces one name; the row's {@code createdAt} is kept across a replace. */
    void save(TenantVariable variable);

    boolean delete(TenantId tenant, String key);
}
