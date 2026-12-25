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
package com.lightningpom.pipeline.client;

import com.lightningpom.core.TenantId;
import java.util.Optional;
import java.util.UUID;

/**
 * The script library the pipeline service reads.
 *
 * <p>The library itself is owned by the asset-operations service; this port is what the pipeline service
 * asks it for. The tenant is an argument of every call rather than an attribute of the store, so a caller
 * that forgot one cannot read another tenant's scripts.
 */
public interface ScriptStore {

    /** The script named by {@code id}, or empty when this tenant holds no such script. */
    Optional<Script> find(TenantId tenant, UUID id);
}
