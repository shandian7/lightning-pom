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
package com.lightningpom.core.usecase;

import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;

/** Lists the caller's tenant's assets. Metadata only; the secret never leaves its sealed form. */
public final class ListAssetsUseCase {

    private final AssetStore assets;

    public ListAssetsUseCase(AssetStore assets) {
        this.assets = assets;
    }

    /** One page, with the scope pushed into the store so the total counts only rows the caller may see. */
    public PageResult<Asset> page(Principal caller, String query, PageRequest request) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, Action.READ_ASSETS, ResourceType.ASSET);
        String needle = query == null || query.isBlank() ? null : query.trim();
        return assets.page(caller.tenant(), scope, caller.id(), needle, request);
    }
}
