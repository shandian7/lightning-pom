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
package com.lightningpom.ai.controlplane.api.groups;

import java.util.Map;
import java.util.UUID;

public final class AiCatalogServiceViewGroups {

    private AiCatalogServiceViewGroups() {}

    public record ModelViewIdentity(
            UUID id, UUID providerId, String providerCode, String providerName, boolean providerEnabled) {}

    public record ModelViewSpec(
            String modelType,
            String modelName,
            String displayName,
            Map<String, Object> defaultParams,
            Map<String, Object> extData) {}

    public record ModelViewState(
            int sortOrder,
            boolean enabled,
            boolean tenantEnabled,
            boolean isDefault,
            Map<String, Object> paramsOverride,
            boolean hasCredential,
            boolean usable) {}
}
