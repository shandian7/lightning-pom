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
package com.lightningpom.asset.core.asset;

import java.util.UUID;

/**
 * Drops whatever idle SSH connections a pool holds for one asset.
 *
 * <p>A host-key reset is the one moment a connection that was accepted under the old pin must not be handed
 * to the next request, even though the pool key already carries the pin: clearing the pin first and pinning
 * the same key again later would otherwise let a session opened before the reset be reused after it, without
 * the verifier having run in between. The use case states the fact; the adapter that owns the pool decides
 * what dropping means.
 */
@FunctionalInterface
public interface AssetSessionInvalidator {

    /** The no-op used by tests and deployments without a pool. */
    AssetSessionInvalidator NONE = assetId -> {};

    void evict(UUID assetId);
}
